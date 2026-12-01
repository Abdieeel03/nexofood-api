package lat.nexofood.api.modules.billing.infrastructure.client;

import lombok.Getter;

@Getter
public class DocumentLookupException extends RuntimeException {

    private final boolean serviceUnavailable;

    public DocumentLookupException(String message, boolean serviceUnavailable) {
        super(message);
        this.serviceUnavailable = serviceUnavailable;
    }

    public DocumentLookupException(String message, boolean serviceUnavailable, Throwable cause) {
        super(message, cause);
        this.serviceUnavailable = serviceUnavailable;
    }
}
