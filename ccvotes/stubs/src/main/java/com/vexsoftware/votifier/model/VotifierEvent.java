package com.vexsoftware.votifier.model;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Signatures only (NuVotifier 2.7.3). The real class comes from the Votifier plugin. */
public class VotifierEvent extends Event {
    public Vote getVote() { throw new UnsupportedOperationException(); }
    @Override public HandlerList getHandlers() { throw new UnsupportedOperationException(); }
    public static HandlerList getHandlerList() { throw new UnsupportedOperationException(); }
}
