package org.eqasim.switzerland.ch_cmdp.drtpt;

import static org.junit.Assert.assertEquals;

import java.util.Set;

import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;

public class TestFreeFlowTimes {
	@Test
	public void picksTheFastestOfTwoRoutes() {
		// either branch may be the fast one, so that an arbitrary choice between them cannot pass
		for (String fast : new String[] { "up", "down" }) {
			FreeFlowTimes.PathInfo path = new FreeFlowTimes(twoRoutes(fast)).between(Id.createLinkId("start"),
					Id.createLinkId("end"));

			// two branch links of 1000 m at 20 m/s, plus the 100 m target link at 10 m/s
			assertEquals("time with " + fast + " fast", 110.0, path.time_s(), 1e-6);
			assertEquals("distance with " + fast + " fast", 2100.0, path.distance_m(), 1e-6);
		}
	}

	/** start -> split, then "up" or "down" to merge, then end. The slow branch is longer and slower. */
	private static Network twoRoutes(String fast) {
		Network network = NetworkUtils.createNetwork();
		Node a = node(network, "a", 0, 0);
		Node split = node(network, "split", 100, 0);
		Node up = node(network, "up", 1100, 500);
		Node down = node(network, "down", 1100, -500);
		Node merge = node(network, "merge", 2100, 0);
		Node b = node(network, "b", 2200, 0);

		link(network, "start", a, split, 100, 10);
		for (Node via : new Node[] { up, down }) {
			boolean isFast = via.getId().toString().equals(fast);
			double length = isFast ? 1000 : 5000;
			double speed = isFast ? 20 : 2;
			link(network, via.getId() + "1", split, via, length, speed);
			link(network, via.getId() + "2", via, merge, length, speed);
		}
		link(network, "end", merge, b, 100, 10);
		return network;
	}

	private static Node node(Network network, String id, double x, double y) {
		Node node = network.getFactory().createNode(Id.createNodeId(id), new Coord(x, y));
		network.addNode(node);
		return node;
	}

	private static void link(Network network, String id, Node from, Node to, double length, double speed) {
		Link link = network.getFactory().createLink(Id.createLinkId(id), from, to);
		link.setLength(length);
		link.setFreespeed(speed);
		link.setAllowedModes(Set.of("car"));
		network.addLink(link);
	}
}
