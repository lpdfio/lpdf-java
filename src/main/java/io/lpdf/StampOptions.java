package io.lpdf;

/**
 * What a {@link PdfEngine#stamp} does beyond its defaults: <code>new StampOptions().allowSigned(true)</code>. Each
 * option is off by default.
 */
public final class StampOptions extends Attributes {
    /** No options: a stamp that refuses a signed file. */
    public StampOptions() {
        super("stamp");
    }

    /**
     * Stamp a file that is signed. The bytes its signature covers stay as they were, but Acrobat shows the signature as
     * invalid, since the stamp changes a page after signing. Without it, a signed file is an error.
     */
    public StampOptions allowSigned(boolean allowSigned) {
        set("allow-signed", allowSigned);
        return this;
    }
}
