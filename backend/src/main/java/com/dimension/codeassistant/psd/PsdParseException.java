package com.dimension.codeassistant.psd;

public class PsdParseException extends RuntimeException {

    public PsdParseException(String message) {
        super(message);
    }

    public PsdParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
