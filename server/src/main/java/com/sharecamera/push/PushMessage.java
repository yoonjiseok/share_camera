package com.sharecamera.push;

import java.util.Map;

/**
 * @param data string key/values delivered to the app: always "kind" and "roomId",
 *     plus "gatheringId" where the notification is about one gathering
 */
public record PushMessage(String title, String body, Map<String, String> data) {}
