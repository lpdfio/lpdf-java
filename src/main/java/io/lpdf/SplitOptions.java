package io.lpdf;

/**
 * What a {@link PdfEngine#split} or a {@link PdfEngine#splitEvery} does beyond its defaults:
 * <code>new SplitOptions().allowRestricted(true)</code>. Each option is off by default.
 */
public final class SplitOptions extends Attributes {
    /** No options: a split that refuses a signed file and a file whose owner restricts it. */
    public SplitOptions() {
        super("split");
    }

    /**
     * Split a file that is signed. A signature covers the bytes of its own file, so it is lost in the pieces, and what it
     * looked like still prints. Without it, a signed file is an error that names the file.
     */
    public SplitOptions allowSigned(boolean allowSigned) {
        set("allow-signed", allowSigned);
        return this;
    }

    /**
     * Split a file whose owner password restricts printing or copying, which opens without a password. Without it, such
     * a file is an error that names the file.
     */
    public SplitOptions allowRestricted(boolean allowRestricted) {
        set("allow-restricted", allowRestricted);
        return this;
    }
}
