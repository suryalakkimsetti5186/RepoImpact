import com.vendor.Client;
import com.vendor.Helper;

/** Not compilable on purpose: com.vendor is a library that is not available to the analyzer. */
public class Uses {

    private Processor processor;

    public void chainOnMissingTypeSeveralCandidates() {
        Helper.create().process();
    }

    public void chainOnMissingTypeOneCandidate() {
        Helper.create().onlyHere();
    }

    public void libraryCallOnly() {
        Client c = new Client();
        c.send();
    }

    public void knownReceiverButBrokenArgument() {
        processor.run(Helper.jobName());
    }

    public void ordinaryResolvedCall() {
        processor.run("nightly");
    }
}
