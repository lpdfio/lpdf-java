package io.lpdf;

import java.util.Map;

/**
 * What this build of the engine makes of a license key: see {@link PdfEngine#checkLicenseKey(String)}. Everything but
 * the status is there only once the key's signature verified, so an expired key, or a paid key on a build released
 * after its term, still names its license while an unreadable one says nothing further: an unverified key's contents
 * are its author's claims, not facts.
 *
 * @param status  one of <code>licensed</code>, <code>no_key</code>, <code>expired</code>,
 *                <code>released_after_term</code>, <code>version_mismatch</code>, <code>wrong_product</code>,
 *                <code>unknown_key</code>, <code>bad_signature</code> or <code>malformed</code>
 * @param product which Codesense product the key was issued for
 * @param tier    <code>community</code>, <code>professional</code> or <code>enterprise</code>
 * @param expires when a Community key stops validating, ISO 8601 UTC; null on a paid key, which the clock never ends
 * @param covers  the end of a paid key's term, ISO 8601 UTC: the key works on every build of the engine released by
 *                then, and reads <code>released_after_term</code> on a later one; null on a Community key
 * @param license the license number, as the customer reads it: <code>L-7K3M9Q</code>
 * @param key     which key this is on its license: 1, 2, 3 in issue order
 */
public record LicenseCheck(
        String status, String product, String tier, String expires, String covers, String license, Integer key) {
    /** True only for a key this engine renders with, without the attribution line. */
    public boolean isLicensed() {
        return "licensed".equals(status);
    }

    /** The engine's report, as its answer to <code>check_license</code> gives it. */
    static LicenseCheck of(Map<String, Object> answer) {
        return new LicenseCheck(
                answer.get("status") instanceof String status ? status : "malformed",
                answer.get("product") instanceof String product ? product : null,
                answer.get("tier") instanceof String tier ? tier : null,
                answer.get("expires") instanceof String expires ? expires : null,
                answer.get("covers") instanceof String covers ? covers : null,
                answer.get("license") instanceof String license ? license : null,
                answer.get("key") instanceof Number number ? Integer.valueOf(number.intValue()) : null);
    }
}
