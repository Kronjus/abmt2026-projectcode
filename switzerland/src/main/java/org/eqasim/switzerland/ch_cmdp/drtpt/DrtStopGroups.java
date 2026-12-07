package org.eqasim.switzerland.ch_cmdp.drtpt;

/** The two zones the DRT statistics are kept for. Assigned by location, never by name. */
public final class DrtStopGroups {
	public static final String TOWN = "town";
	public static final String CORRIDOR = "corridor";
	/** Homes outside every town radius and village core, only used for reporting. */
	public static final String OUTSIDE = "outside";

	private DrtStopGroups() {
	}
}
