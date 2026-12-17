package shortly.mandmcorp.dev.shortly.service.cc.telephony;

/** The provider or its API can't be reached or refused the request (telephony spec 10). */
public class ProviderDown extends RuntimeException {
    public ProviderDown(String message) {
        super(message);
    }
}
