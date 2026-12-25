package com.sharecamera.push;

import java.util.List;

/** Delivers one notification to a set of device push tokens. Implementations never log tokens. */
public interface PushSender {

    /** @return the tokens the push provider reported as no longer registered */
    List<String> send(List<String> pushTokens, PushMessage message);
}
