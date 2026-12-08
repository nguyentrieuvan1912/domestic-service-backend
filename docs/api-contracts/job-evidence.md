# Job evidence and completion acceptance

Booking owns evidence metadata, assignment access, and the related chat messages. New multipart uploads store the media in the existing Cloudinary account as authenticated assets. PostgreSQL stores metadata, the asset reference, and its chat message. Previously uploaded photo bytes remain readable from PostgreSQL.

## Authenticated routes

All paths are under `/api/v1/booking/bookings/{bookingId}/evidence` and require the existing bearer session.

| Method | Path | Purpose |
|---|---|---|
| GET | base path | List visible evidence and thumbnail URLs |
| POST | base path | STAFF uploads one multipart part `file`, with `stage` (`BEFORE` or `AFTER`) and `requestKey`. Mobile sends one request per selected file. |
| POST | base path | Legacy JSON `{stage,requestKey,imageBase64}` for existing app versions |
| GET | `/{id}/original` | Returns `type,sha256` with signed cloud `url` or legacy image `dataUrl`, private/no-store |
| GET | `/{id}/image` | Legacy original bytes or a redirect to the signed Cloudinary media |
| DELETE | `/{id}` | Owning STAFF withdraws the file before completion, HTTP 204 |

List fields are `id,bookingId,assignmentId,staffId,stage,mimeType,sha256,width,height,messageId,createdAt,thumbnailUrl`. Staff sees their own evidence. The owning customer and admin can read all visible evidence for the booking. Chat retains its existing message type and exposes `evidenceId,evidenceBookingId,evidenceStage,evidenceMimeType`.

The multipart limit is strictly below 10,000,000 bytes per image or video. Cloudinary validates image and video media. The legacy JSON route keeps the original JPEG/PNG 2 MiB and five-files-per-stage limits. Request keys use 1–120 alphanumeric characters, underscores or hyphens. The same bytes cannot appear twice in active evidence for one booking and staff member. An identical request can be retried with the same key while the record is visible.

## Lifecycle

BEFORE uploads are accepted when the worker is en route or in progress. AFTER uploads require the worker to be in progress. Upload, withdrawal and completion coordinate through the same staff and booking locks. A successful upload commits evidence metadata, history and the chat message after Cloudinary accepts the file. If the transaction rolls back, Booking attempts to remove the uploaded asset.

The assigned worker can remove either type while the assignment and booking are editable. The gallery and chat lose access immediately upon commit. The cloud removal worker retries the Cloudinary deletion and requests CDN invalidation. A withdrawal leaves an audit record and updates the chat to show that the attachment was removed. Completed assignments retain read-only evidence, even if a customer deletes their chat history.

Completion still requires at least one active item of either media type per stage for each worker. This is enforced by the workflow service and the PostgreSQL trigger. Migration V22 adds cloud references and the withdrawal lifecycle.

## Verification

`JobEvidencePostgresTests` uses disposable PostgreSQL with `EVIDENCE_POSTGRES_VERIFY=true` and `EVIDENCE_TEST_URL`. Set `EVIDENCE_CLOUD_TEST_VIDEO` to a small MP4 and supply the configured Cloudinary environment variables to exercise real image and video upload, signed viewing and cloud deletion. Test media uses an isolated booking and is removed at the end.
