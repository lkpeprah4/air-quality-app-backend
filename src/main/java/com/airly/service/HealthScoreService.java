package com.airly.service;

import com.airly.dto.HealthProfile;
import com.airly.dto.HealthRiskResponse;
import com.airly.dto.HealthScoreResponse;
import org.springframework.stereotype.Service;

// Daily Health Score: reduces today's air quality + the user's profile to a
// single number out of 100 (higher = better). Unlike the risk score, personal
// factors are dampened (halved) so the number reads more like "how good is
// today for you" than a mirror of risk.
@Service
public class HealthScoreService {

    private final HealthRiskCalculator calculator;

    public HealthScoreService(HealthRiskCalculator calculator) {
        this.calculator = calculator;
    }

    public HealthScoreResponse score(int aqi, HealthProfile p) {
        int aqiBase = calculator.aqiBaseScore(aqi);
        int personal = calculator.personalRiskPoints(p);
        int healthScore = Math.max(0, Math.min(100, 100 - (aqiBase + personal / 2)));

        HealthRiskResponse risk = calculator.analyze(aqi, p);

        return new HealthScoreResponse(
                healthScore,
                risk.riskLevel(),
                risk.colorHex(),
                aqi,
                risk.recommendations()
        );
    }
}
