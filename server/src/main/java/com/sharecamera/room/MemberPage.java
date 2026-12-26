package com.sharecamera.room;

import java.util.List;

/** @param nextCursor null on the last page */
public record MemberPage(List<RoomDetailResponse.Member> members, String nextCursor) {}
