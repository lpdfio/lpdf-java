package io.lpdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Splits: an existing PDF cut into pieces, each a PDF made for printing, through the engine's {@code split} request. */
class SplitTest {
    /** A page object: {@code /Type /Page}, and not {@code /Pages} or another name that starts with it. */
    private static final Pattern PAGE = Pattern.compile("/Type\\s*/Page(?![s\\w])");

    private final PdfEngine engine = L.engine();

    @Test
    void a_split_returns_a_pdf_for_each_page_scope_in_order_with_the_pages_it_names() {
        var pieces = engine.split(new PdfSource().name("five.pdf").pdf(pdf(5)), List.of("1", "2-4", "5-last", "odd"));

        assertTrue(latin1(pieces.get(0)).startsWith("%PDF-"));
        assertEquals(List.of(1L, 3L, 1L, 3L), pageCounts(pieces));
    }

    @Test
    void split_every_cuts_a_piece_for_each_so_many_pages_the_last_one_shorter() {
        var five = new PdfSource().name("five.pdf").pdf(pdf(5));

        assertEquals(List.of(2L, 2L, 1L), pageCounts(engine.splitEvery(five, 2)));
        assertEquals(List.of(1L, 1L, 1L, 1L, 1L), pageCounts(engine.splitEvery(five, 1)));
    }

    @Test
    void a_page_the_pdf_does_not_have_is_an_engine_error_that_names_the_file_and_the_piece() {
        var contract = new PdfSource().name("contract.pdf").pdf(pdf(5));

        var error = assertThrows(EngineException.class, () -> engine.split(contract, List.of("1-3", "4-9")));

        assertEquals("contract.pdf: piece 2 (4-9): the PDF has no page 9: it has 5 pages", error.getMessage());
    }

    @Test
    void a_file_whose_owner_restricts_printing_is_refused_unless_allow_restricted_is_set() {
        var limited = new PdfSource().name("limited.pdf")
                .pdf(render(2, "<output encrypt=\"aes-256\" allow=\"print\"/>", new RenderOptions().ownerPassword("owner")));

        var error = assertThrows(EngineException.class, () -> engine.splitEvery(limited, 1));
        var pieces = engine.splitEvery(limited, 1, new SplitOptions().allowRestricted(true));

        assertEquals(
                "limited.pdf: the owner restricts printing or copying: set the allow-restricted option to split it anyway",
                error.getMessage());
        assertEquals(List.of(1L, 1L), pageCounts(pieces));
        assertFalse(pieces.stream().anyMatch(piece -> latin1(piece).contains("/Encrypt")));
    }

    @Test
    void a_signed_file_is_refused_unless_allow_signed_is_set() {
        var signed = new PdfSource().name("signed.pdf").pdf(StampTest.certifiedPdf());

        var error = assertThrows(EngineException.class, () -> engine.split(signed, List.of("1")));
        var pieces = engine.split(signed, List.of("1"), new SplitOptions().allowSigned(true));

        assertTrue(error.getMessage().startsWith("signed.pdf: the file is signed"), error.getMessage());
        assertTrue(error.getMessage().endsWith("set the allow-signed option to split it without the signature"), error.getMessage());
        assertEquals(List.of(1L), pageCounts(pieces));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void a_count_of_pages_under_1_is_an_engine_error_that_names_the_file(int pages) {
        var one = new PdfSource().name("one.pdf").pdf(pdf(1));

        var error = assertThrows(EngineException.class, () -> engine.splitEvery(one, pages));

        assertEquals("one.pdf: a piece holds a whole number of pages, 1 or more, not " + pages, error.getMessage());
    }

    @Test
    void no_pieces_is_an_engine_error() {
        var error = assertThrows(EngineException.class,
                () -> engine.split(new PdfSource().name("one.pdf").pdf(pdf(1)), List.of()));

        assertEquals("one.pdf: no pieces were given: give split at least one page scope", error.getMessage());
    }

    @Test
    void a_source_without_its_name_or_pdf_or_a_null_piece_is_refused_before_the_engine() {
        var nameless = new PdfSource().pdf(pdf(1));
        var empty = new PdfSource().name("a.pdf");
        var one = new PdfSource().name("one.pdf").pdf(pdf(1));

        var withoutName = assertThrows(IllegalArgumentException.class, () -> engine.split(nameless, List.of("1")));
        var withoutPdf = assertThrows(IllegalArgumentException.class, () -> engine.splitEvery(empty, 1));
        var nullPiece = assertThrows(NullPointerException.class, () -> engine.split(one, Arrays.asList("1", null)));

        assertEquals("<pdf-source> needs name: set it with .name(…)", withoutName.getMessage());
        assertEquals("<pdf-source> needs pdf: set it with .pdf(…)", withoutPdf.getMessage());
        assertEquals("piece 2 is null", nullPiece.getMessage());
    }

    /** A PDF of {@code pages} pages, rendered by the engine. */
    private byte[] pdf(int pages) {
        return render(pages, "", new RenderOptions());
    }

    private byte[] render(int pages, String output, RenderOptions options) {
        var sections = IntStream.rangeClosed(1, pages)
                .mapToObj(i -> "<section><layout><text>Page " + i + "</text></layout></section>")
                .collect(Collectors.joining());
        return engine.render("<lpdf version=\"1\"><document>" + output + sections + "</document></lpdf>", options);
    }

    /** How many pages each piece has: its page objects, which the split writes uncompressed. */
    private static List<Long> pageCounts(List<byte[]> pieces) {
        return pieces.stream().map(piece -> PAGE.matcher(latin1(piece)).results().count()).toList();
    }

    private static String latin1(byte[] pdf) {
        return new String(pdf, StandardCharsets.ISO_8859_1);
    }
}
