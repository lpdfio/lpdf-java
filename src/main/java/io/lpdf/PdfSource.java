package io.lpdf;

/**
 * An existing PDF for {@link PdfEngine#merge} or {@link PdfEngine#split}: its name and the PDF's bytes. It needs
 * <code>name</code> and <code>pdf</code>.
 */
public final class PdfSource extends Attributes {
    /** A source with nothing set. */
    public PdfSource() {
        super("pdf-source", "name", "pdf");
    }

    /** The file's name, such as <code>contract-b.pdf</code>. Every error about the file names it. */
    public PdfSource name(String name) {
        set("name", name);
        return this;
    }

    /** The PDF's bytes. */
    public PdfSource pdf(byte[] pdf) {
        set("pdf", pdf);
        return this;
    }
}
