package io.lpdf;

/**
 * Thrown when the engine refuses a document, a stamp, an invoice or the file of a merge or a split, saying what to
 * change; a render, a stamp, a merge, a split or the reading of an invoice runs past its timeout, its memory cap or the
 * JVM's heap; or the engine crashes.
 */
public final class EngineException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /**
     * The message of a call that crashes the engine, the same in every SDK of Lpdf: a stamp, a merge or a split names
     * itself and asks for its PDFs, and any other call is a render, which asks for the document.
     */
    static String crashed(String work) {
        var what = switch (work) {
            case "stamp", "merge", "split" -> work;
            default -> "render";
        };
        var files = switch (work) {
            case "stamp", "split" -> "the PDF";
            case "merge" -> "the PDFs";
            default -> "the document";
        };
        return "The engine crashed during the " + what + ". This is a bug in Lpdf, or the " + what
                + " ran out of memory before its cap stopped it: please report it with " + files
                + " at https://github.com/lpdfio/lpdf/issues.";
    }

    /** An engine error with the message the engine gave. */
    public EngineException(String message) {
        super(message);
    }

    EngineException(String message, Throwable cause) {
        super(message, cause);
    }
}
