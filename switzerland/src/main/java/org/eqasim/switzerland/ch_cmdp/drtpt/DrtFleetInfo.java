package org.eqasim.switzerland.ch_cmdp.drtpt;

import java.net.URL;

import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.fleet.FleetReader;
import org.matsim.contrib.dvrp.fleet.FleetSpecification;
import org.matsim.contrib.dvrp.fleet.FleetSpecificationImpl;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigGroup;

/** Size and service window of the DRT fleet, read from the fleet file of the {@code drt} mode. */
public record DrtFleetInfo(int vehicles, double serviceSeconds, double serviceBegin, double serviceEnd) {
	public static DrtFleetInfo read(Config config) {
		MultiModeDrtConfigGroup multiMode = MultiModeDrtConfigGroup.get(config);
		DrtConfigGroup drt = multiMode.getModalElements().stream()
				.filter(m -> DrtPtConfigGroup.DRT_MODE.equals(m.getMode())).findFirst()
				.orElseThrow(() -> new IllegalStateException("The configuration has no drt mode"));
		URL url = ConfigGroup.getInputFileURL(config.getContext(), drt.getVehiclesFile());

		FleetSpecification fleet = new FleetSpecificationImpl();
		new FleetReader(fleet, new IntegerLoadType("passengers")).parse(url);

		double service = 0.0;
		double begin = Double.POSITIVE_INFINITY;
		double end = 0.0;
		for (var vehicle : fleet.getVehicleSpecifications().values()) {
			service += vehicle.getServiceEndTime() - vehicle.getServiceBeginTime();
			begin = Math.min(begin, vehicle.getServiceBeginTime());
			end = Math.max(end, vehicle.getServiceEndTime());
		}
		return new DrtFleetInfo(fleet.getVehicleSpecifications().size(), service, begin, end);
	}
}
