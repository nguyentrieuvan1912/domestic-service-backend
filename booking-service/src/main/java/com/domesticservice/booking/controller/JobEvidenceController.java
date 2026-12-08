package com.domesticservice.booking.controller;
import com.domesticservice.booking.service.JobEvidenceService;
import java.net.URI;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
@RestController
@RequestMapping("/api/v1/booking/bookings/{bookingId}/evidence")
public class JobEvidenceController {
 private final JobEvidenceService service;
 public JobEvidenceController(JobEvidenceService service){this.service=service;}
 @GetMapping public List<Map<String,Object>> list(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long bookingId){return service.list(token,bookingId);}
 @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE) public Map<String,Object> upload(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long bookingId,@RequestBody Map<String,Object> body){return service.upload(token,bookingId,body);}
 @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
 public Map<String,Object> uploadMedia(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long bookingId,
                                     @RequestParam String stage,@RequestParam String requestKey,@RequestParam MultipartFile file){
  return service.uploadMedia(token,bookingId,stage,requestKey,file);
 }
 @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
 public void remove(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long bookingId,@PathVariable long id){service.remove(token,bookingId,id);}
 @GetMapping("/{id}/original") public ResponseEntity<Map<String,Object>> original(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long bookingId,@PathVariable long id){return ResponseEntity.ok().header("Cache-Control","private, no-store").body(service.original(token,bookingId,id));}
 @GetMapping("/{id}/image") public ResponseEntity<byte[]> image(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long bookingId,@PathVariable long id){var image=service.image(token,bookingId,id);if(image.get("cloud_url")!=null)return ResponseEntity.status(HttpStatus.FOUND).header("Cache-Control","private, no-store").location(URI.create(service.cloudRedirect(image))).build();return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.get("mime_type").toString())).header("Cache-Control","private, no-store").header("X-Content-Type-Options","nosniff").header("Content-Disposition","inline; filename=\"evidence-"+id+(image.get("mime_type").equals("image/png")?".png":".jpg")+"\"").body((byte[])image.get("image_data"));}
}
