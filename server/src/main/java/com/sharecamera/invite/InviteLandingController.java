package com.sharecamera.invite;

import com.sharecamera.common.ApiException;
import com.sharecamera.config.AppProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * What a person sees who opens an invite link ({invite base}/i/{code}) on a phone without
 * the app: the room's name and member count, store buttons, and a link that opens the app.
 * With the app installed the operating system opens the app instead of this page.
 *
 * This is not a web version of the app (CLAUDE.md: "웹에서 보기" is not built): no photos,
 * no login, no scripts, nothing loaded from elsewhere. All dynamic text is HTML-escaped.
 */
@RestController
public class InviteLandingController {

    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9]{1,64}$");
    private static final MediaType HTML = new MediaType("text", "html", StandardCharsets.UTF_8);

    private final InviteService inviteService;
    private final AppProperties.Links links;

    public InviteLandingController(InviteService inviteService, AppProperties properties) {
        this.inviteService = inviteService;
        this.links = properties.links();
    }

    @GetMapping("/i/{code}")
    public ResponseEntity<String> landing(@PathVariable("code") String code) {
        InviteService.InvitePreviewResponse invite = null;
        if (CODE.matcher(code).matches()) {
            try {
                invite = inviteService.preview(code);
            } catch (ApiException e) {
                // Unknown code: the "not found" page below.
            }
        }
        HttpStatus status = invite == null ? HttpStatus.NOT_FOUND : HttpStatus.OK;
        return ResponseEntity.status(status)
                .contentType(HTML)
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'")
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "no-referrer")
                .body(page(code, invite));
    }

    private String page(String code, InviteService.InvitePreviewResponse invite) {
        String title;
        String message;
        boolean joinable = invite != null && invite.valid();
        if (invite == null) {
            title = "초대 링크를 찾을 수 없어요";
            message = "링크가 잘못됐을 수 있어요. 초대한 친구에게 새 링크를 부탁해 주세요.";
        } else if (!invite.valid()) {
            title = "초대 링크가 만료됐어요";
            message = "초대한 친구에게 새 링크를 부탁해 주세요.";
        } else {
            title = invite.roomName();
            message = "친구 " + invite.memberCount() + "명이 사진을 모으고 있어요. 앱에서 방에 들어가 함께 찍어 보세요.";
        }

        StringBuilder actions = new StringBuilder();
        if (joinable) {
            // The code matched CODE above, so it is safe inside a URL; it is escaped anyway.
            actions.append(button("primary", links.appScheme() + "://i/" + code, "앱에서 열기"));
        }
        if (notBlank(links.appStoreUrl())) {
            actions.append(button("store", links.appStoreUrl(), "App Store에서 받기"));
        }
        if (notBlank(links.playStoreUrl())) {
            actions.append(button("store", playStoreUrl(joinable ? code : null), "Google Play에서 받기"));
        }

        return """
                <!DOCTYPE html>
                <html lang="ko">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <meta name="robots" content="noindex">
                <title>%s</title>
                <style>
                :root { color-scheme: light dark; }
                * { box-sizing: border-box; }
                body { margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
                       padding: 24px; background: #FFF7F0; color: #2B2420;
                       font-family: -apple-system, BlinkMacSystemFont, "Apple SD Gothic Neo", "Noto Sans KR", sans-serif; }
                main { width: 100%%; max-width: 380px; padding: 36px 28px 28px; border-radius: 28px; background: #FFFFFF;
                       box-shadow: 0 12px 40px rgba(120, 72, 40, 0.12); text-align: center; }
                .badge { display: inline-block; margin-bottom: 18px; padding: 6px 14px; border-radius: 999px;
                         background: #FFE9D6; color: #B4571E; font-size: 13px; font-weight: 600; }
                h1 { margin: 0 0 12px; font-size: 26px; line-height: 1.3; word-break: keep-all; overflow-wrap: anywhere; }
                p { margin: 0 0 28px; font-size: 16px; line-height: 1.6; color: #6B5F57; word-break: keep-all; }
                a.button { display: block; margin-top: 12px; padding: 16px; border-radius: 16px; font-size: 16px;
                           font-weight: 700; text-decoration: none; }
                a.primary { background: #FF7A2F; color: #FFFFFF; }
                a.store { background: #F4EEE9; color: #2B2420; }
                small { display: block; margin-top: 22px; font-size: 13px; line-height: 1.5; color: #9A8F87; }
                @media (prefers-color-scheme: dark) {
                  body { background: #1C1815; color: #F5EFEA; }
                  main { background: #2A2420; box-shadow: none; }
                  .badge { background: #4A3324; color: #FFB98A; }
                  p { color: #C4B8AF; }
                  a.store { background: #3A322D; color: #F5EFEA; }
                  small { color: #8E837B; }
                }
                </style>
                </head>
                <body>
                <main>
                <span class="badge">%s</span>
                <h1>%s</h1>
                <p>%s</p>
                %s<small>%s</small>
                </main>
                </body>
                </html>
                """.formatted(
                        escape(title),
                        joinable ? "사진 모임 초대" : "초대 링크",
                        escape(title),
                        escape(message),
                        actions,
                        joinable ? "앱을 설치한 뒤 이 링크를 다시 열면 방으로 들어가요." : "사진은 앱에서 방 멤버만 볼 수 있어요.");
    }

    /**
     * The Play Store hands the "referrer" value to the app after installation (Play Install
     * Referrer), so the app can continue to the invited room.
     */
    private String playStoreUrl(String code) {
        String url = links.playStoreUrl();
        if (code == null) {
            return url;
        }
        String referrer = URLEncoder.encode("invite_code=" + code, StandardCharsets.UTF_8);
        return url + (url.contains("?") ? "&" : "?") + "referrer=" + referrer;
    }

    private static String button(String kind, String href, String label) {
        return "<a class=\"button " + kind + "\" href=\"" + escape(href) + "\">" + escape(label) + "</a>\n";
    }

    private static String escape(String text) {
        return HtmlUtils.htmlEscape(text, StandardCharsets.UTF_8.name());
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
