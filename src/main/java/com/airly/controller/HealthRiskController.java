package com.airly.controller;

import com.airly.dto.AirQualityResponse;
import com.airly.dto.HealthProfile;
import com.airly.dto.HealthRiskResponse;
import com.airly.entity.Location;
import com.airly.repository.LocationRepository;
import com.airly.service.AirQualityService;
import com.airly.service.HealthRiskCalculator;
import com.airly.service.HistoryService;
import org.springframework.web.bind.annotation.*;

// POST /api/health-risk?locationId=1
// Body: { "age": 32, "gender": "female", "asthma": true, "heartDisease": false,
//         "pregnancy": false, "outdoorActivity": "medium", "smoking": "none" }
// Returns a Low/Moderate/High/Very High verdict with personalised advice.
@RestController
@RequestMapping("/api/health-risk")
public class HealthRiskController {

    private final AirQualityService airQualityService;
    private final HistoryService historyService;
    private final HealthRiskCalculator healthRiskCalculator;
    private final LocationRepository locationRepository;

    public HealthRiskController(AirQualityService airQualityService,
                                HistoryService historyService,
                                HealthRiskCalculator healthRiskCalculator,
                                LocationRepository locationRepository) {
        this.airQualityService = airQualityService;
        this.historyService = historyService;
        this.healthRiskCalculator = healthRiskCalculator;
        this.locationRepository = locationRepository;
    }

    @PostMapping
    public HealthRiskResponse analyze(@RequestParam Long locationId, @RequestBody HealthProfile profile) {
        Location location = locationRepository.findById(locationId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown location id: " + locationId));

        AirQualityResponse reading = airQualityService.fetchCurrent(location.getLat(), location.getLon());
        historyService.recordReading(location, reading);

        return healthRiskCalculator.analyze(reading.aqi(), profile);
    }
}
