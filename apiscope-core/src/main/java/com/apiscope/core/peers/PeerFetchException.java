package com.apiscope.core.peers;

/**
 * A peer endpoint fetch failed. The message is always a short
 * plain-English summary chosen at the failure site — never a raw
 * exception message, which could contain the peer URL or host name.
 * The peer token is never included.
 */
public class PeerFetchException extends Exception {

    public PeerFetchException(String message) {
        super(message);
    }
}
