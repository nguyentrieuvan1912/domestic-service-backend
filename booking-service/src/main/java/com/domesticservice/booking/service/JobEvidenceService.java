package com.domesticservice.booking.service;

import com.domesticservice.booking.repository.JobEvidenceRepository;
import com.domesticservice.common.web.ServiceHttpClient;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static com.domesticservice.booking.service.BookingOperationsService.*;

@Service
public class JobEvidenceService {
 private static final Set<String> EDITABLE_BOOKINGS = Set.of("CONFIRMED", "ACCEPTED", "STAFF_ASSIGNED", "IN_PROGRESS");
 private final BookingOperationsService ops;
 private final JobEvidenceRepository repository;
 private final ObjectMapper json;
 private final ComplaintMediaService cloud;

 public JobEvidenceService(BookingOperationsService ops, JobEvidenceRepository repository, ObjectMapper json, ComplaintMediaService cloud) {
  this.ops = ops;
  this.repository = repository;
  this.json = json;
  this.cloud = cloud;
 }
 private Map<String,Object> authorize(String token,long id){
  var actor=ops.actor(token,"CUSTOMER","STAFF","ADMIN");var book=repository.booking(id,false);
  if(book==null)throw error(HttpStatus.NOT_FOUND,"Không tìm thấy đơn.");
  long user=ServiceHttpClient.userId(actor);
  if("CUSTOMER".equals(actor.get("role")) && ((Number)book.get("customer_id")).longValue()!=user || "STAFF".equals(actor.get("role")) && repository.assignment(id,user,false).isEmpty())throw error(HttpStatus.NOT_FOUND,"Không tìm thấy minh chứng của tài khoản này.");
  return actor;
 }
 public List<Map<String,Object>> list(String token,long id) {
  var actor=authorize(token,id);
  var rows=repository.list(id,"STAFF".equals(actor.get("role"))?ServiceHttpClient.userId(actor):null);
  for (var row : rows) {
   if (row.remove("cloud_url") instanceof String url) row.put("thumbnailUrl", cloud.evidenceAttachment(url,true).url());
  }
  return rows;
 }

 public Map<String,Object> image(String token,long booking,long id) {
  var actor=authorize(token,booking);
  var image=repository.image(booking,id);
  if(image==null || "STAFF".equals(actor.get("role")) && number(image,"staff_id")!=ServiceHttpClient.userId(actor))
   throw error(HttpStatus.NOT_FOUND,"Không tìm thấy tệp minh chứng.");
  return image;
 }

 public Map<String,Object> original(String token,long booking,long id) {
  var row=image(token,booking,id);
  if(row.get("cloud_url") instanceof String url) {
   var file=cloud.evidenceAttachment(url,false);
   String preview=file.type().equals("video")?cloud.evidenceAttachment(url,true).url():file.url();
   return Map.of("type",file.type(),"url",file.url(),"dataUrl",preview,"sha256",row.get("sha256"));
  }
  String dataUrl="data:"+row.get("mime_type")+";base64,"+Base64.getEncoder().encodeToString((byte[])row.get("image_data"));
  return Map.of("type","image","dataUrl",dataUrl,"sha256",row.get("sha256"));
 }

 @Transactional
 public Map<String,Object> uploadMedia(String token,long id,String stage,String key,MultipartFile file) {
  var actor=ops.actor(token,"STAFF");
  validateRequest(stage,key);
  var upload=cloud.prepareEvidence(file);
  return persist(actor,id,stage,key,upload.fingerprint(),upload);
 }

 private static void validateRequest(String stage,String key) {
  if(!List.of("BEFORE","AFTER").contains(stage) || !key.matches("[A-Za-z0-9_-]{1,120}"))
   throw error(HttpStatus.BAD_REQUEST,"Mục minh chứng hoặc mã yêu cầu không hợp lệ.");
 }

 private Map<String,Object> persist(Map<String,Object> actor,long id,String stage,String key,String hash,
                                    ComplaintMediaService.Upload upload) {
  long staff=ServiceHttpClient.userId(actor);
  var job=lockJob(id,staff);
  var previous=repository.previous(id,staff,key);
  if(!previous.isEmpty()) {
   var saved=previous.getFirst();
   if(!hash.equals(saved.get("sha256")) || !stage.equals(saved.get("stage")) || saved.get("removed_at")!=null)
    throw error(HttpStatus.CONFLICT,"Mã gửi đã dùng cho tệp khác hoặc tệp đã bị xóa.");
   return Map.of("id",saved.get("id"),"messageId",saved.get("message_id"),"saved",true);
  }
  requireEditable(job);
  if(stage.equals("AFTER") && !"IN_PROGRESS".equals(job.assignment().get("execution_status")))
   throw error(HttpStatus.CONFLICT,"Chỉ được tải minh chứng sau khi ca đã bắt đầu.");
  long assignmentId=number(job.assignment(),"id");
  if(repository.duplicate(id,staff,hash))
   throw error(HttpStatus.CONFLICT,"Tệp này đã có trong minh chứng của ca.");
  var conversation=repository.conversation(id,staff);
  if(!"ACTIVE".equals(conversation.get("status")))throw error(HttpStatus.CONFLICT,"Hội thoại của ca đã đóng.");
  long conversationId=number(conversation,"id");
  var stored=cloud.uploadEvidence(upload);
  boolean video=upload.type().equals("video");
  String preview=cloud.evidenceAttachment(stored.url(),true).url();
  String caption=(video?"Video":"Ảnh")+" minh chứng "+(stage.equals("BEFORE")?"TRƯỚC":"SAU")+" thực hiện dịch vụ · "+job.booking().get("booking_code");
  long message=repository.message(conversationId,staff,caption,preview,key);
  long evidence=repository.saveCloud(id,assignmentId,staff,stage,key,video?"video/mp4":"image/jpeg",stored.url(),hash,stored.width(),stored.height(),message);
  repository.audit(id,staff,Objects.toString(job.booking().get("status")),evidence,stage,
      json.writeValueAsString(Map.of("messageId",message,"conversationId",conversationId,"recipientId",job.booking().get("customer_id"),
          "senderId",staff,"senderName",Objects.toString(actor.get("fullName"),"Nhân viên"))));
  return Map.of("id",evidence,"messageId",message,"conversationId",conversationId,"saved",true);
 }

 @Transactional
 public void remove(String token,long booking,long evidence) {
  long staff=ServiceHttpClient.userId(ops.actor(token,"STAFF"));
  var job=lockJob(booking,staff);
  var row=repository.removable(number(job.assignment(),"id"),evidence);
  if(row==null) throw error(HttpStatus.NOT_FOUND,"Không tìm thấy tệp minh chứng của bạn.");
  if(row.get("removed_at")!=null) return;
  requireEditable(job);
  repository.remove(evidence,number(row,"message_id"));
 }

 @Scheduled(fixedDelay=15000,initialDelay=20000)
 public void purgeRemovedMedia() {
  for(var row:repository.pendingCloudRemovals()) {
   if(cloud.destroyEvidence((String)row.get("cloud_url"))) repository.recordCloudRemoval(number(row,"id"));
  }
 }

 private record Job(Map<String,Object> booking,Map<String,Object> assignment) {}

 private Job lockJob(long id,long staff) {
  ops.lockStaff(staff);
  var book=repository.booking(id,true);
  if(book==null) throw error(HttpStatus.NOT_FOUND,"Không tìm thấy đơn.");
  var assignments=repository.assignment(id,staff,true);
  if(assignments.isEmpty()) throw error(HttpStatus.NOT_FOUND,"Bạn chưa nhận ca này.");
  return new Job(book,assignments.getFirst());
 }

 private static void requireEditable(Job job) {
  if(!EDITABLE_BOOKINGS.contains(job.booking().get("status")) || !"ACCEPTED".equals(job.assignment().get("status"))
      || !List.of("EN_ROUTE","IN_PROGRESS").contains(job.assignment().get("execution_status")))
   throw error(HttpStatus.CONFLICT,"Chỉ được thêm hoặc xóa minh chứng trước khi xác nhận nghiệm thu.");
 }

 private static long number(Map<String,Object> row,String field) {
  return ((Number)row.get(field)).longValue();
 }
}
