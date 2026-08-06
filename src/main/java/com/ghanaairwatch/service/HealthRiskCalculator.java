package com.ghanaairwatch.service;

import com.ghanaairwatch.dto.HealthAnalyticsResponse;
import com.ghanaairwatch.dto.HealthProfile;
import com.ghanaairwatch.dto.HealthRiskResponse;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// The Health Risk Calculator. It has two jobs:
//
//  1. Quick health analytics (GET /api/health-analytics) that turn a raw AQI
//     number into a colour band and a short, profile-tailored message. Also
//     reused by chat, alerts and the heatmap via levelFor()/colorFor().
//
//  2. The full Health Risk Engine (POST /api/health-risk and
//     /api/health-score): today's AQI plus the user's personal details (age,
//     asthma, heart disease, pregnancy, outdoor activity, smoking) become a
//     0-100 risk score, a Low/Moderate/High/Very High verdict, a dynamically
//     built advice list and a "Based on: ..." summary of which personal
//     factors applied.
@Service
public class HealthRiskCalculator {

    // --- Quick health analytics (AQI colour bands) ---

    private record Band(String label, String colorHex, int max) {}

    private static final Band[] BANDS = {
            new Band("Good", "#4FD8A8", 50),
            new Band("Moderate", "#F0D23C", 100),
            new Band("Unhealthy for sensitive groups", "#F0A23C", 150),
            new Band("Unhealthy", "#EF6F5B", 200),
            new Band("Very unhealthy", "#C94F4F", Integer.MAX_VALUE),
    };

    private static final Map<String, Map<String, String>> ADVICE = Map.of(
            "general", Map.of(
                    "Good", "Air is fine for any outdoor activity today.",
                    "Moderate", "Fine for most people. Watch for symptoms if unusually sensitive.",
                    "Unhealthy for sensitive groups", "General public unaffected. Keep outdoor sessions shorter during peak hours.",
                    "Unhealthy", "Reduce prolonged or heavy outdoor exertion.",
                    "Very unhealthy", "Avoid outdoor exertion. Keep windows closed."
            ),
            "asthma", Map.of(
                    "Good", "No restrictions expected.",
                    "Moderate", "Keep a reliever inhaler on hand if outdoors for long periods.",
                    "Unhealthy for sensitive groups", "Limit outdoor exertion, watch for chest tightness.",
                    "Unhealthy", "Stay indoors. Avoid outdoor exercise today.",
                    "Very unhealthy", "Remain indoors with windows closed. Seek care if symptoms appear."
            ),
            "child", Map.of(
                    "Good", "Safe for normal outdoor play.",
                    "Moderate", "Fine for play, avoid long periods near busy roads.",
                    "Unhealthy for sensitive groups", "Shorten outdoor play, especially near traffic.",
                    "Unhealthy", "Keep play brief and supervised, or move indoors.",
                    "Very unhealthy", "Keep children indoors for the day."
            ),
            "elderly", Map.of(
                    "Good", "No restrictions expected.",
                    "Moderate", "Fine for light activity such as walking.",
                    "Unhealthy for sensitive groups", "Limit time outdoors, particularly with heart or lung conditions.",
                    "Unhealthy", "Avoid outdoor exertion. Rest indoors during peak haze hours.",
                    "Very unhealthy", "Stay indoors. Contact a doctor if breathless or dizzy."
            )
    );

    // --- Full Health Risk Engine ---

    // AQI base score (0-100 points), bucketed rather than linear.
    public int aqiBaseScore(int aqi) {
        if (aqi <= 50) return 5;      // Good
        if (aqi <= 100) return 20;    // Moderate
        if (aqi <= 150) return 40;    // Unhealthy for sensitive groups
        if (aqi <= 200) return 60;    // Unhealthy
        if (aqi <= 300) return 80;    // Very unhealthy
        return 95;                    // Hazardous
    }

    // Personal risk factor points, added on top of the AQI base score.
    public int personalRiskPoints(HealthProfile p) {
        if (p == null) return 0;
        int points = 0;
        if (p.age() >= 65 || p.age() <= 5) {
            points += 15;
        } else if (p.age() >= 50) {
            points += 8;
        }
        if (p.asthma()) points += 15;
        if (p.heartDisease()) points += 15;
        if (p.pregnancy()) points += 10;
        if ("current".equals(p.smoking())) points += 12;
        else if ("former".equals(p.smoking())) points += 5;
        if ("high".equals(p.outdoorActivity())) points += 10;
        else if ("medium".equals(p.outdoorActivity())) points += 5;
        return points;
    }

    // Total risk score = AQI base + personal points, capped at 100.
    public int riskScore(int aqi, HealthProfile p) {
        return Math.min(100, aqiBaseScore(aqi) + personalRiskPoints(p));
    }

    public HealthRiskResponse analyze(int aqi, HealthProfile profile) {
        int score = riskScore(aqi, profile);
        String level = levelForScore(score);
        return new HealthRiskResponse(
                level,
                colorFor(level),
                score,
                adviceFor(score, aqi, profile),
                List.of(basedOn(profile))
        );
    }

    // Rule-based advice: built dynamically from whichever conditions trigger,
    // never hardcoded per combination.
    private List<String> adviceFor(int riskScore, int aqi, HealthProfile p) {
        List<String> advice = new ArrayList<>();
        boolean triggered = false;

        if (riskScore >= 50) {
            advice.add("Avoid strenuous outdoor activity and rest indoors.");
            triggered = true;
        }
        if (p != null && "current".equals(p.smoking())) {
            advice.add("Smoking worsens the effects of air pollution — consider quitting.");
            triggered = true;
        }
        if (aqi > 100) {
            advice.add("Limit time outdoors and rest during peak haze hours.");
            triggered = true;
        }
        if (p != null && p.pregnancy()) {
            advice.add("Stay well hydrated and avoid poorly ventilated areas.");
            triggered = true;
        }
        if (p != null && p.asthma()) {
            advice.add("Keep rescue inhaler accessible; watch for early symptoms.");
            triggered = true;
        }
        if (!triggered) {
            advice.add("Air quality is favorable — no special precautions needed today.");
        }
        return advice;
    }

    // "Based on: ..." summary. Priority order: pregnancy, current smoker,
    // age 65+, asthma, heart disease, then the remaining factors. Falls back
    // to "General population" when no personal factors applied.
    public String basedOn(HealthProfile p) {
        if (p == null) return "General population";
        List<String> factors = new ArrayList<>();
        if (p.pregnancy()) factors.add("Pregnancy");
        if ("current".equals(p.smoking())) factors.add("Current smoker");
        if (p.age() >= 65) factors.add("Age 65 or over");
        if (p.asthma()) factors.add("Asthma");
        if (p.heartDisease()) factors.add("Heart disease");
        if (p.age() <= 5) factors.add("Age 5 or under");
        if (p.age() >= 50 && p.age() < 65) factors.add("Age 50-64");
        if ("former".equals(p.smoking())) factors.add("Former smoker");
        if ("high".equals(p.outdoorActivity())) factors.add("High outdoor activity");
        if (factors.isEmpty()) return "General population";
        return "Based on: " + String.join(", ", factors);
    }

    // Risk level buckets for the 0-100 score.
    private String levelForScore(int score) {
        if (score < 25) return "Low";
        if (score < 50) return "Moderate";
        if (score < 75) return "High";
        return "Very High";
    }

    // --- Quick analytics entry point (profile passed as a string id) ---

    public HealthAnalyticsResponse analyze(int aqi, String profileId) {
        Band band = bandFor(aqi);
        String safeProfile = ADVICE.containsKey(profileId) ? profileId : "general";
        String advice = ADVICE.get(safeProfile).get(band.label());
        return new HealthAnalyticsResponse(band.label(), band.colorHex(), advice, safeProfile);
    }

    // Public helpers so other features (chat, heatmap) reuse the same bands
    // instead of duplicating the thresholds.
    public String levelFor(int aqi) {
        return bandFor(aqi).label();
    }

    public String colorFor(int aqi) {
        return bandFor(aqi).colorHex();
    }

    public String colorFor(String level) {
        return switch (level) {
            case "Low" -> "#4FD8A8";
            case "Moderate" -> "#F0D23C";
            case "High" -> "#EF6F5B";
            default -> "#C94F4F";
        };
    }

    private Band bandFor(int aqi) {
        for (Band b : BANDS) {
            if (aqi <= b.max()) return b;
        }
        return BANDS[BANDS.length - 1];
    }
}
