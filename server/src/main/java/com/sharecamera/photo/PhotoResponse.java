package com.sharecamera.photo;

import java.time.Instant;
import java.util.UUID;

/**
 * A photo as one viewer sees it.
 *
 * @param locked true when the photo is over the free limit
 * @param thumbUrl short-lived address of the grid image; null while pending, and null for a
 *     locked photo unless the viewer uploaded it
 * @param previewUrl same rules as thumbUrl, for the large view
 */
public record PhotoResponse(
        UUID id,
        UUID gatheringId,
        UUID uploaderId,
        String status,
        String source,
        int width,
        int height,
        Instant takenAt,
        Instant uploadedAt,
        boolean locked,
        Instant lockExpiresAt,
        int heartCount,
        boolean hearted,
        boolean mine,
        String thumbUrl,
        String previewUrl) {}
