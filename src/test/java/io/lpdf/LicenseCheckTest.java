package io.lpdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What the engine makes of a license key. A key that comes back licensed is signed with the key this build trusts, which
 * a test has no way to make: these are the answers every build gives, and the paid key's report is read as the engine
 * writes it.
 */
class LicenseCheckTest {
    @Test
    void without_a_key_the_engine_is_not_licensed() {
        var check = L.engine().checkLicenseKey();

        assertEquals(new LicenseCheck("no_key", null, null, null, null, null, null), check);
        assertFalse(check.isLicensed());
    }

    @Test
    void a_key_that_is_not_a_token_is_malformed() {
        var check = L.engine().checkLicenseKey("not-a-key");

        assertEquals("malformed", check.status());
        assertFalse(check.isLicensed());
    }

    @Test
    void the_key_checked_is_the_one_set_on_the_engine() {
        var engine = L.engine().setLicenseKey("not-a-key");

        assertEquals("malformed", engine.checkLicenseKey().status());
        assertEquals("no_key", engine.setLicenseKey("").checkLicenseKey().status());
    }

    @Test
    void a_paid_key_on_a_later_release_reports_the_end_of_its_term() {
        var check = LicenseCheck.of(Map.of(
                "status", "released_after_term", "product", "lpdf", "tier", "professional",
                "covers", "2027-03-04T00:00:00Z", "license", "L-7K3M9Q", "key", 3));

        assertEquals(
                new LicenseCheck("released_after_term", "lpdf", "professional", null, "2027-03-04T00:00:00Z",
                        "L-7K3M9Q", 3),
                check);
        assertFalse(check.isLicensed());
    }
}
