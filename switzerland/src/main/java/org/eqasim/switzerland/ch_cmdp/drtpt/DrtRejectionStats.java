package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import com.google.inject.Singleton;

/**
 * Counts the DRT requests and the rejections of an iteration by origin group, coarse period and distance class (spec
 * 4.4). A rejection is not an error: the agent is teleported (see {@link RejectionFallbackPassengerEngine}), and the
 * rate per cell is a key output of S1.
 */
@Singleton
public class DrtRejectionStats {
	/** The cell of a request. */
	public record Key(String group, int period, int distanceClass) {
	}

	public record Row(Key key, long requests, long rejections) {
		public double rate() {
			return requests == 0 ? 0.0 : (double) rejections / requests;
		}
	}

	private final Map<Key, LongAdder> requests = new ConcurrentHashMap<>();
	private final Map<Key, LongAdder> rejections = new ConcurrentHashMap<>();

	public void request(Key key) {
		requests.computeIfAbsent(key, k -> new LongAdder()).increment();
	}

	public void rejection(Key key) {
		rejections.computeIfAbsent(key, k -> new LongAdder()).increment();
	}

	public long totalRequests() {
		return requests.values().stream().mapToLong(LongAdder::sum).sum();
	}

	public long totalRejections() {
		return rejections.values().stream().mapToLong(LongAdder::sum).sum();
	}

	public List<Row> rows() {
		List<Key> keys = new ArrayList<>(requests.keySet());
		rejections.keySet().stream().filter(k -> !requests.containsKey(k)).forEach(keys::add);
		keys.sort(Comparator.comparing(Key::group).thenComparingInt(Key::period).thenComparingInt(Key::distanceClass));
		List<Row> rows = new ArrayList<>();
		for (Key key : keys) {
			rows.add(new Row(key, requests.getOrDefault(key, new LongAdder()).sum(),
					rejections.getOrDefault(key, new LongAdder()).sum()));
		}
		return rows;
	}

	public void reset() {
		requests.clear();
		rejections.clear();
	}

	/** Appends the rows of the iteration and a total row (group {@code all}); writes the header first. */
	public void append(Path file, int iteration) throws IOException {
		boolean header = !Files.exists(file);
		try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
				StandardOpenOption.APPEND)) {
			if (header) {
				writer.write("iteration,group,period,distanceClass,requests,rejections,rate\n");
			}
			for (Row row : rows()) {
				writer.write(String.format(Locale.ROOT, "%d,%s,%d,%d,%d,%d,%.4f%n", iteration, row.key().group(),
						row.key().period(), row.key().distanceClass(), row.requests(), row.rejections(), row.rate()));
			}
			long total = totalRequests();
			long rejected = totalRejections();
			writer.write(String.format(Locale.ROOT, "%d,all,all,all,%d,%d,%.4f%n", iteration, total, rejected,
					total == 0 ? 0.0 : (double) rejected / total));
		}
	}
}
