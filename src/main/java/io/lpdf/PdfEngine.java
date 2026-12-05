package io.lpdf;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders PDFs: an XML template, or a document built with {@link L}. Make one with {@link L#engine()}, load the fonts,
 * images and files it needs, and render as many times as needed, from any thread: each render runs on the caller's
 * thread, in a fresh instance of the engine.
 *
 * <pre>{@code
 * var engine = L.engine().setLicenseKey(key);
 * byte[] pdf = engine.render(xml);
 * }</pre>
 */
public final class PdfEngine {
    /** Bytes of entropy sent with a request that has a password: one 256-bit key's worth. */
    private static final int ENTROPY_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private volatile String licenseKey = "";
    private final EngineOptions options;
    private final WasmRunner wasm;
    private final Map<String, byte[]> fonts = new ConcurrentHashMap<>();
    private final Map<String, byte[]> images = new ConcurrentHashMap<>();
    private final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private final Map<String, byte[]> profiles = new ConcurrentHashMap<>();
    private final Map<String, String> markdownStyles = new ConcurrentHashMap<>();

    /** An engine with the options left out: a timeout of 5 seconds and a memory cap of 1024 MB. */
    public PdfEngine() {
        this(new EngineOptions());
    }

    /** An engine with {@code options}, which it reads now: a later change to them doesn't change the engine. */
    public PdfEngine(EngineOptions options) {
        this.options = copy(Objects.requireNonNull(options, "options"));
        this.wasm = new WasmRunner(this.options.timeout(), this.options.maxMemoryMb());
    }

    /** An engine that runs {@code wasm} in place of the engine's own, for the tests. */
    PdfEngine(EngineOptions options, WasmRunner wasm) {
        this.options = copy(options);
        this.wasm = wasm;
    }

    private static EngineOptions copy(EngineOptions options) {
        return new EngineOptions().timeout(options.timeout()).maxMemoryMb(options.maxMemoryMb())
                .srcFallback(options.srcFallback());
    }

    // ── License ───────────────────────────────────────────────────────────────

    /**
     * Sets the license key, and returns this engine. Without one, or with <code>""</code>, each PDF carries the
     * attribution line.
     */
    public PdfEngine setLicenseKey(String key) {
        licenseKey = Objects.requireNonNull(key, "key");
        return this;
    }

    /** What the engine makes of the key set on it: see {@link #checkLicenseKey(String)}. */
    public LicenseCheck checkLicenseKey() {
        return checkLicenseKey(licenseKey);
    }

    /**
     * What the engine makes of {@code key}: valid, expired, for another product, and which license and key it is. It
     * is the engine's own verdict, reached by the code a render runs, so {@link LicenseCheck#isLicensed()} means PDFs
     * come out without the attribution line here. A key the portal considers good still reads
     * <code>unknown_key</code> in a build that doesn't trust the key it was signed with.
     */
    public LicenseCheck checkLicenseKey(String key) {
        var answer = wasm.checkLicense(Objects.requireNonNull(key, "key"));
        return new LicenseCheck(
                answer.get("status") instanceof String status ? status : "malformed",
                answer.get("product") instanceof String product ? product : null,
                answer.get("tier") instanceof String tier ? tier : null,
                answer.get("expires") instanceof String expires ? expires : null,
                answer.get("license") instanceof String license ? license : null,
                answer.get("key") instanceof Number number ? Integer.valueOf(number.intValue()) : null);
    }

    // ── Loading ───────────────────────────────────────────────────────────────

    /** Loads a TTF or OTF font for the font of the assets whose <code>ref</code>, or with no ref whose name, is {@code name}. */
    public PdfEngine loadFont(String name, byte[] bytes) {
        fonts.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(bytes, "bytes"));
        return this;
    }

    /** Loads an image (JPEG, PNG, WebP, GIF, TIFF, BMP or SVG) for the image of the assets whose <code>ref</code>, or with no ref whose name, is {@code name}. */
    public PdfEngine loadImage(String name, byte[] bytes) {
        images.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(bytes, "bytes"));
        return this;
    }

    /**
     * Loads the bytes of a file the document carries, for the <code>file</code> of its <code>attachments</code> whose
     * <code>ref</code>, or with no ref whose name, is {@code name}. The PDF carries them as they are.
     */
    public PdfEngine loadFile(String name, byte[] bytes) {
        files.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(bytes, "bytes"));
        return this;
    }

    /**
     * Loads an ICC color profile, for the <code>profile</code> of the assets whose <code>ref</code>, or with no ref
     * whose name, is {@code name}: the press profile a PDF/X document names in its output.
     */
    public PdfEngine loadProfile(String name, byte[] bytes) {
        profiles.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(bytes, "bytes"));
        return this;
    }

    /**
     * Loads the text of a file of Markdown rules, whose root is a <code>markdown-styles</code>, for the {@code src} that
     * names it in <code>&lt;markdown-styles src="…"&gt;</code>.
     */
    public PdfEngine loadMarkdownStyles(String src, String text) {
        markdownStyles.put(Objects.requireNonNull(src, "src"), Objects.requireNonNull(text, "text"));
        return this;
    }

    // ── Rendering ─────────────────────────────────────────────────────────────

    /** Renders an XML template to a PDF: see {@link #render(String, RenderOptions)}. */
    public byte[] render(String xml) {
        return render(xml, new RenderOptions());
    }

    /**
     * Renders an XML template to a PDF, on the caller's thread.
     *
     * @throws EngineException          when the engine refuses the document, saying what to change, the render runs past
     *                                  the timeout or needs more memory than the cap or the JVM's heap has, or the
     *                                  engine crashes
     * @throws IllegalArgumentException when the data can't be written as JSON the engine reads: see
     *                                  {@link RenderOptions#data(Object)}
     */
    public byte[] render(String xml, RenderOptions options) {
        Objects.requireNonNull(xml, "xml");
        Objects.requireNonNull(options, "options");
        var request = request("render_pdf", xml, Sources.ofXml(xml), options);
        if (options.data() != null) request.put("data", new Json.Data(options.data()));
        else if (options.dataJson() != null) request.put("data", new Json.Raw(options.dataJson()));
        return wasm.pdf(request);
    }

    /** Renders a document built with {@link L} to a PDF: see {@link #render(PdfDocument, RenderOptions)}. */
    public byte[] render(PdfDocument document) {
        return render(document, new RenderOptions());
    }

    /**
     * Renders a document built with {@link L} to a PDF, on the caller's thread. Its data, which binds the
     * <code>data-*</code> attributes of an XML template, is not used.
     *
     * @throws EngineException when the engine refuses the document, saying what to change, the render runs past the
     *                         timeout or needs more memory than the cap or the JVM's heap has, or the engine crashes
     */
    public byte[] render(PdfDocument document, RenderOptions options) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(options, "options");
        return wasm.pdf(request("render_tree_pdf", Json.write(document), Sources.ofTree(document), options));
    }

    /** Draws PNG images over the pages of an existing PDF: see {@link #stamp(byte[], List, StampOptions)}. */
    public byte[] stamp(byte[] pdf, List<StampAttr> stamps) {
        return stamp(pdf, stamps, new StampOptions());
    }

    /**
     * Draws PNG images over the pages of an existing PDF, and returns the PDF with them, on the caller's thread. Nothing
     * is laid out: each image is drawn in its stamp's box, over the pages its <code>page</code> names.
     *
     * <p>The output is the input, byte for byte, with an incremental update after it, so an owner password and its
     * permissions stay. A signed file is an error unless {@link StampOptions#allowSigned} is set: the bytes its
     * signature covers stay, but Acrobat shows the signature as invalid, since the stamp changes a page after signing.
     * A PDF/A file stays PDF/A. Without a license key each stamped page gets the attribution line in its top-right
     * corner. A stamp covers what is under it and doesn't remove it: the text under an image can still be selected and
     * found, so a stamp is not a redaction.
     *
     * @param pdf     the bytes of the PDF to stamp
     * @param stamps  the stamps, drawn in this order
     * @param options what the stamp does beyond its defaults
     * @throws IllegalArgumentException when a stamp lacks its image, page, width or height
     * @throws EngineException          when the input is not a PDF, needs a password to open, is signed without
     *                                  {@link StampOptions#allowSigned}, or doesn't have a page a stamp names; an image
     *                                  is not a PNG or a stamp's options are wrong; or the stamp runs past the timeout
     *                                  or needs more memory than the cap or the JVM's heap has, or the engine crashes
     */
    public byte[] stamp(byte[] pdf, List<StampAttr> stamps, StampOptions options) {
        Objects.requireNonNull(pdf, "pdf");
        Objects.requireNonNull(stamps, "stamps");
        Objects.requireNonNull(options, "options");
        var images = new LinkedHashMap<String, Object>();
        var names = new IdentityHashMap<byte[], String>();
        var list = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < stamps.size(); i++) {
            var stamp = stamps.get(i);
            if (stamp == null) throw new NullPointerException("stamp " + (i + 1) + " is null");
            var node = new LinkedHashMap<>(stamp.values());
            var image = (byte[]) node.remove("image");
            var name = names.computeIfAbsent(image, bytes -> {
                var named = "stamp-" + names.size();
                images.put(named, Base64.getEncoder().encodeToString(bytes));
                return named;
            });
            var stamped = new LinkedHashMap<String, Object>();
            stamped.put("image", name);
            stamped.putAll(node);
            list.add(stamped);
        }
        var request = new LinkedHashMap<String, Object>();
        request.put("method", "stamp");
        request.put("key", licenseKey);
        request.put("pdf", Base64.getEncoder().encodeToString(pdf));
        request.put("images", images);
        request.put("stamps", list);
        request.put("options", options.values());
        return wasm.pdf(request);
    }

    /** Merges existing PDFs into one PDF made for printing: see {@link #merge(List, MergeOptions)}. */
    public byte[] merge(List<PdfSource> sources) {
        return merge(sources, new MergeOptions());
    }

    /**
     * Merges existing PDFs into one PDF made for printing, and returns it, on the caller's thread. Nothing is laid out:
     * each source page is drawn on a page of the size it has as a viewer shows it, in the order of the sources, with the
     * annotations that print flattened from their stored appearances, so forms, links and bookmarks are gone and what
     * prints is what the page looked like. Layers cross over, each on or off by default as it prints in its source. The
     * output is made for printing, not for reading on screen, and its version is the highest among the sources'.
     *
     * <p>Each source opens without a password. A file that needs one, a file whose owner password restricts printing or
     * copying (unless {@link MergeOptions#allowRestricted}), a signed file (unless {@link MergeOptions#allowSigned}), a
     * form field that has a value and no stored appearance, which would print blank, or a value in a form that asks a
     * viewer to redraw its fields (NeedAppearances), which may print out of date, and a file that can't be read are
     * each an error that names the file. {@link MergeOptions#doubleSided} adds a blank side after a document with an
     * odd number of pages. Without a license key each merged page gets the attribution line in its top-right corner,
     * with no link.
     *
     * @param sources the files to merge, in the order of the pages
     * @param options what the merge does beyond its defaults
     * @throws IllegalArgumentException when a source lacks its name or its PDF
     * @throws EngineException          when the list is empty, or a file is not a PDF or can't be merged, saying which
     *                                  and why; or the merge runs past the timeout or needs more memory than the cap or
     *                                  the JVM's heap has, or the engine crashes
     */
    public byte[] merge(List<PdfSource> sources, MergeOptions options) {
        Objects.requireNonNull(sources, "sources");
        Objects.requireNonNull(options, "options");
        var files = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < sources.size(); i++) {
            var source = sources.get(i);
            if (source == null) throw new NullPointerException("source " + (i + 1) + " is null");
            var file = new LinkedHashMap<>(source.values());
            file.put("pdf", Base64.getEncoder().encodeToString((byte[]) file.get("pdf")));
            files.add(file);
        }
        var request = new LinkedHashMap<String, Object>();
        request.put("method", "merge");
        request.put("key", licenseKey);
        request.put("sources", files);
        request.put("options", options.values());
        return wasm.pdf(request);
    }

    /** Splits an existing PDF into a PDF for each page scope: see {@link #split(PdfSource, List, SplitOptions)}. */
    public List<byte[]> split(PdfSource source, List<String> pieces) {
        return split(source, pieces, new SplitOptions());
    }

    /**
     * Splits an existing PDF into a PDF for each page scope of {@code pieces}, and returns them in order, on the caller's
     * thread. A scope is written as a stamp's page is: <code>3</code>, <code>2-4</code>, <code>1,3,5-last</code>,
     * <code>last</code>, <code>odd</code>, <code>even</code> or <code>each</code>. A piece holds its scope's pages in the
     * file's order, each once, and pieces may share pages.
     *
     * <p>Each piece is made as {@link #merge(List, MergeOptions)} makes its pages: each page drawn as it looked, with the
     * annotations that print flattened, so forms, links and bookmarks are gone. A piece holds only what its pages use, so
     * one page of a long file comes out small. The file is refused as a merge refuses one, and every error names it, and
     * the piece and its scope when it is about one: <code>contract.pdf: piece 2 (4-9): the PDF has no page 9: it has 5
     * pages</code>. A split makes 10,000 pieces at most. Without a license key each page of each piece gets the
     * attribution line.
     *
     * @param source  the file to split
     * @param pieces  the page scope of each piece, in the order of the pieces
     * @param options what the split does beyond its defaults
     * @throws IllegalArgumentException when the source lacks its name or its PDF
     * @throws EngineException          when no piece is given, or more than 10,000; a scope can't be read or names a page
     *                                  the file doesn't have, or none; the file is not a PDF or can't be split, saying
     *                                  why; or the split runs past the timeout or needs more memory than the cap or the
     *                                  JVM's heap has, or the engine crashes
     */
    public List<byte[]> split(PdfSource source, List<String> pieces, SplitOptions options) {
        Objects.requireNonNull(pieces, "pieces");
        for (int i = 0; i < pieces.size(); i++) {
            if (pieces.get(i) == null) throw new NullPointerException("piece " + (i + 1) + " is null");
        }
        return split(source, "pieces", List.copyOf(pieces), options);
    }

    /** Splits an existing PDF into pieces of so many pages: see {@link #splitEvery(PdfSource, int, SplitOptions)}. */
    public List<byte[]> splitEvery(PdfSource source, int pages) {
        return splitEvery(source, pages, new SplitOptions());
    }

    /**
     * Splits an existing PDF into pieces of {@code pages} pages each, the last one shorter when they don't divide, and
     * returns them in order, on the caller's thread: <code>splitEvery(source, 1)</code> is a PDF for each page. It makes
     * and refuses pieces as {@link #split(PdfSource, List, SplitOptions)} does.
     *
     * @param source  the file to split
     * @param pages   the pages of each piece, 1 or more
     * @param options what the split does beyond its defaults
     * @throws IllegalArgumentException when the source lacks its name or its PDF
     * @throws EngineException          when {@code pages} is less than 1 or makes more than 10,000 pieces; the file is
     *                                  refused as a split refuses it, naming the file; or the split runs past the
     *                                  timeout or needs more memory than the cap or the JVM's heap has, or the engine
     *                                  crashes
     */
    public List<byte[]> splitEvery(PdfSource source, int pages, SplitOptions options) {
        return split(source, "every", pages, options);
    }

    /** The engine's {@code split} of {@code source}, cut by {@code cut}: its {@code pieces} or its {@code every}. */
    private List<byte[]> split(PdfSource source, String cut, Object value, SplitOptions options) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(options, "options");
        var file = new LinkedHashMap<>(source.values());
        file.put("pdf", Base64.getEncoder().encodeToString((byte[]) file.get("pdf")));
        var request = new LinkedHashMap<String, Object>();
        request.put("method", "split");
        request.put("key", licenseKey);
        request.put("source", file);
        request.put(cut, value);
        request.put("options", options.values());
        return wasm.pdfs(request);
    }

    // ── Requests ──────────────────────────────────────────────────────────────

    /**
     * {@link LCrossIndustryInvoice#generatePdf(PdfEngine, String, GeneratePdfOptions)}'s read of the invoice: the
     * engine's {@code extract_invoice_data} on this engine, so its timeout and memory cap hold for the read as they do
     * for the render.
     */
    Map<String, Object> extractInvoiceData(byte[] invoiceXml, String invoiceMap) {
        return wasm.extractInvoiceData(invoiceXml, invoiceMap);
    }

    /**
     * {@link LCrossIndustryInvoice#generatePdf(PdfEngine, String, GeneratePdfOptions)}: a render of a template with
     * {@code invoice}, its XML as base64, the map and the values read from it.
     */
    byte[] renderInvoice(String template, Map<String, Object> invoice, Object data, String createdOn) {
        var request = request("render_pdf", template, Sources.ofXml(template), new RenderOptions().createdOn(createdOn));
        if (data != null) request.put("data", new Json.Data(data));
        request.put("invoice", invoice);
        return wasm.pdf(request);
    }

    /**
     * {@link LCrossIndustryInvoice#generatePdf(PdfEngine, PdfDocument, GeneratePdfOptions)}: a render of a document
     * built in code with {@code invoice}, its XML as base64.
     */
    byte[] renderInvoice(PdfDocument document, Map<String, Object> invoice, String createdOn) {
        var request = request("render_tree_pdf", Json.write(document), Sources.ofTree(document), new RenderOptions().createdOn(createdOn));
        request.put("invoice", invoice);
        return wasm.pdf(request);
    }

    /** A render's request: the input, the files it names and the loaded ones, and the options of the render. */
    private Map<String, Object> request(String method, String input, Sources sources, RenderOptions options) {
        var reader = this.options.srcFallback();
        // Fonts without a reader are the loaded ones alone, as the .NET SDK sends them.
        var fonts = reader == null ? new LinkedHashMap<>(this.fonts) : Sources.resolve(sources.fonts, this.fonts, reader);
        var images = Sources.resolve(sources.images, this.images, reader);
        var files = Sources.require(sources.files, this.files, reader, "file", "attachments", "loadFile");
        var profiles = Sources.require(sources.profiles, this.profiles, reader, "profile", "assets", "loadProfile");
        var styles = Sources.styles(sources.markdownStyles, markdownStyles, reader);

        var request = new LinkedHashMap<String, Object>();
        request.put("method", method);
        request.put("key", licenseKey);
        request.put("input", input);
        request.put("fonts", base64(fonts));
        if (!images.isEmpty()) request.put("images", base64(images));
        if (!files.isEmpty()) request.put("files", base64(files));
        if (!profiles.isEmpty()) request.put("profiles", base64(profiles));
        if (!styles.isEmpty()) request.put("markdown_styles", styles);

        if (options.userPassword() != null) request.put("user_password", options.userPassword());
        if (options.ownerPassword() != null) request.put("owner_password", options.ownerPassword());
        if (options.skipEncryption()) request.put("skip_encryption", true);
        // Entropy for AES-256 with a password: random bytes the engine doesn't make, from the platform's secure
        // generator, fresh for each render.
        if (options.userPassword() != null || options.ownerPassword() != null) {
            var entropy = new byte[ENTROPY_BYTES];
            RANDOM.nextBytes(entropy);
            request.put("entropy", Base64.getEncoder().encodeToString(entropy));
        }
        if (options.createdOn() != null) request.put("created_on", options.createdOn());
        return request;
    }

    private static Map<String, String> base64(Map<String, byte[]> bytes) {
        var encoded = new LinkedHashMap<String, String>();
        bytes.forEach((name, value) -> encoded.put(name, Base64.getEncoder().encodeToString(value)));
        return encoded;
    }
}
