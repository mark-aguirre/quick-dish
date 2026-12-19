package ph.quickdish.api.privacy;

import java.util.Set;

/**
 * Where a data-subject request is. Identity verification is a state rather than a checkbox because it is the step
 * that makes everything after it lawful: answering an access request for somebody who turns out not to be the data
 * subject <em>is</em> the breach the Act is about.
 *
 * <p>The last three are terminal and nothing reopens them. A requester who has been answered was answered, and a
 * register whose closed rows can be tidied up afterwards is not a register; a request that comes back is a new row.
 * The {@code before update} trigger on {@code data_subject_requests} enforces the same thing below this enum.
 */
public enum DataSubjectRequestState {

    RECEIVED,
    IDENTITY_VERIFIED,
    FULFILLED,
    REFUSED,
    WITHDRAWN;

    private static final Set<DataSubjectRequestState> TERMINAL = Set.of(FULFILLED, REFUSED, WITHDRAWN);

    public boolean isTerminal() {
        return TERMINAL.contains(this);
    }

    /** Whether a request in this state may still be closed without being fulfilled. */
    public boolean isOpen() {
        return !isTerminal();
    }
}
