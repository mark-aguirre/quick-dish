package ph.quickdish.api.offline;

/**
 * Where one queued act stands. A shift close and a Z-read are refused while any command of that register is still
 * {@code QUEUED}, because a drawer cannot be counted while money it took has not been written down.
 */
public enum OfflineCommandState {

    QUEUED,
    APPLIED,
    REJECTED
}
