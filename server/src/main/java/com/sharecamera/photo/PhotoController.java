package com.sharecamera.photo;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.photo.PhotoService.HeartResponse;
import com.sharecamera.photo.PhotoService.OriginalUrlResponse;
import com.sharecamera.photo.PhotoService.PhotoListResponse;
import com.sharecamera.photo.PhotoService.StartUploadRequest;
import com.sharecamera.photo.PhotoService.UploadStartResponse;
import com.sharecamera.photo.VideoUploadService.PartUrlsRequest;
import com.sharecamera.photo.VideoUploadService.PartUrlsResponse;
import com.sharecamera.photo.VideoUploadService.StartVideoRequest;
import com.sharecamera.photo.VideoUploadService.UploadedPartsResponse;
import com.sharecamera.photo.VideoUploadService.VideoStartResponse;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PhotoController {

    private final PhotoService photoService;
    private final VideoUploadService videoUploads;

    public PhotoController(PhotoService photoService, VideoUploadService videoUploads) {
        this.photoService = photoService;
        this.videoUploads = videoUploads;
    }

    @PostMapping("/v1/gatherings/{gatheringId}/videos")
    public VideoStartResponse startVideo(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("gatheringId") UUID gatheringId,
            @RequestBody StartVideoRequest request) {
        return videoUploads.start(userId, gatheringId, request);
    }

    @PostMapping("/v1/photos/{photoId}/parts")
    public PartUrlsResponse partUrls(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("photoId") UUID photoId,
            @RequestBody PartUrlsRequest request) {
        return videoUploads.partUrls(userId, photoId, request);
    }

    @GetMapping("/v1/photos/{photoId}/parts")
    public UploadedPartsResponse uploadedParts(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("photoId") UUID photoId) {
        return videoUploads.uploadedParts(userId, photoId);
    }

    @GetMapping("/v1/photos/{photoId}/playback-url")
    public OriginalUrlResponse playbackUrl(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("photoId") UUID photoId) {
        return photoService.playbackUrl(userId, photoId);
    }

    @PostMapping("/v1/gatherings/{gatheringId}/photos")
    public UploadStartResponse start(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("gatheringId") UUID gatheringId,
            @RequestBody StartUploadRequest request) {
        return photoService.start(userId, gatheringId, request);
    }

    @PostMapping("/v1/photos/{photoId}/complete")
    public PhotoResponse complete(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("photoId") UUID photoId) {
        return photoService.complete(userId, photoId);
    }

    @GetMapping("/v1/gatherings/{gatheringId}/photos")
    public PhotoListResponse list(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("gatheringId") UUID gatheringId,
            @RequestParam(name = "uploaderId", required = false) UUID uploaderId,
            @RequestParam(name = "sort", required = false) String sort,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return photoService.list(userId, gatheringId, uploaderId, sort, cursor, limit);
    }

    @GetMapping("/v1/photos/{photoId}/original-url")
    public OriginalUrlResponse originalUrl(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("photoId") UUID photoId) {
        return photoService.originalUrl(userId, photoId);
    }

    @DeleteMapping("/v1/photos/{photoId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("photoId") UUID photoId) {
        photoService.remove(userId, photoId);
    }

    @PutMapping("/v1/photos/{photoId}/heart")
    public HeartResponse heart(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("photoId") UUID photoId) {
        return photoService.setHeart(userId, photoId, true);
    }

    @DeleteMapping("/v1/photos/{photoId}/heart")
    public HeartResponse unheart(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("photoId") UUID photoId) {
        return photoService.setHeart(userId, photoId, false);
    }
}
