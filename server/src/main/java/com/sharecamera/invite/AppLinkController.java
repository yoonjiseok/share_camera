package com.sharecamera.invite;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The files that let the invite link ({invite base}/i/{code}) open the app directly:
 * iOS universal links and Android app links. Generated from configuration; each answers
 * 404 while its values are not configured.
 */
@RestController
public class AppLinkController {

    private final AppProperties.Links links;

    public AppLinkController(AppProperties properties) {
        this.links = properties.links();
    }

    @GetMapping(value = "/.well-known/apple-app-site-association", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> appleAppSiteAssociation() {
        if (isBlank(links.iosTeamId()) || isBlank(links.iosBundleId())) {
            throw notConfigured();
        }
        String appId = links.iosTeamId().strip() + "." + links.iosBundleId().strip();
        return Map.of(
                "applinks",
                Map.of("details", List.of(Map.of("appIDs", List.of(appId), "components", List.of(Map.of("/", "/i/*"))))));
    }

    @GetMapping(value = "/.well-known/assetlinks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<Map<String, Object>> assetLinks() {
        List<String> fingerprints = links.androidCertFingerprints() == null
                ? List.of()
                : links.androidCertFingerprints().stream()
                        .map(String::strip)
                        .filter(f -> !f.isEmpty())
                        .toList();
        if (isBlank(links.androidPackage()) || fingerprints.isEmpty()) {
            throw notConfigured();
        }
        return List.of(Map.of(
                "relation",
                List.of("delegate_permission/common.handle_all_urls"),
                "target",
                Map.of(
                        "namespace", "android_app",
                        "package_name", links.androidPackage().strip(),
                        "sha256_cert_fingerprints", fingerprints)));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static ApiException notConfigured() {
        return new ApiException(ErrorCode.NOT_FOUND, "찾을 수 없어요.");
    }
}
