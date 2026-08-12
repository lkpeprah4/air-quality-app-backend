package com.ghanaairwatch.service;

import com.ghanaairwatch.dto.AirQualityResponse;
import com.ghanaairwatch.dto.ChatResponse;
import com.ghanaairwatch.dto.PredictionResponse;
import com.ghanaairwatch.entity.Location;
import com.ghanaairwatch.repository.LocationRepository;
import org.springframework.stereotype.Service;

// Rule-based "AI" chat assistant. It can't reason like a real LLM, but it
// recognises common questions (jogging, masks, children, forecast, weather)
// and answers them with the LIVE AQI and weather for the selected city.
@Service
public class ChatAssistant {

    private final AirQualityService airQualityService;
    private final HistoryService historyService;
    private final HealthRiskCalculator bands;
    private final LocationRepository locationRepository;

    public ChatAssistant(AirQualityService airQualityService,
                         HistoryService historyService,
                         HealthRiskCalculator bands,
                         LocationRepository locationRepository) {
        this.airQualityService = airQualityService;
        this.historyService = historyService;
        this.bands = bands;
        this.locationRepository = locationRepository;
    }

    public ChatResponse reply(String question, Long locationId) {
        Location location = locationRepository.findById(locationId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown location id: " + locationId));

        AirQualityResponse current = airQualityService.fetchCurrent(location.getLat(), location.getLon());
        historyService.recordReading(location, current);

        String aqi = current.aqi() + " (" + bands.levelFor(current.aqi()) + ")";
        String q = question == null ? "" : question.toLowerCase().trim();

        String reply;
        if (q.isEmpty()) {
            reply = "Hey there! I'm your AirWatch buddy, happy to help. Try asking things like "
                    + "\"Can I jog today?\", \"Should I wear a mask?\", \"Is it safe for my kids?\" "
                    + "or \"How's the weather?\".";
        } else if (q.matches(".*\\b(hi|hello|hey|yo)\\b.*") && q.split("\\s+").length <= 3) {
            reply = "Hey! Great to see you. " + summary(current);
        } else if (q.contains("jog") || q.contains("run") || q.contains("exercise")
                || q.contains("workout") || q.contains("gym") || q.contains("sport")) {
            reply = joggingAdvice(current);
        } else if (q.contains("mask")) {
            reply = "Today's AQI is " + aqi + ". "
                    + (current.aqi() >= 150
                    ? "I'd say yes — if you really need to go out, grab an N95 or FFP2 mask. It filters those fine particles that cause the most harm."
                    : current.aqi() >= 100
                    ? "If you're sensitive or planning to be outdoors a while, a mask isn't a bad idea."
                    : "Good news — the air's fine today, so most people can leave the mask at home.");
        } else if (q.contains("window")) {
            reply = "With the AQI at " + aqi + ", "
                    + (current.aqi() >= 100
                    ? "I'd keep windows and doors shut for now to stop the pollution from creeping in."
                    : "you're good to throw the windows open — the air is perfectly acceptable.");
        } else if (q.contains("kid") || q.contains("child") || q.contains("school") || q.contains("baby")) {
            reply = "Today's AQI is " + aqi + ". "
                    + (current.aqi() >= 100
                    ? "Little ones are extra sensitive to pollution, so I'd keep outdoor play short and move it indoors if you can."
                    : "The kids can play outside today — just try to keep them off the busy roads.");
        } else if (q.contains("asthma") || q.contains("breath") || q.contains("inhaler") || q.contains("lung")) {
            reply = "Today's AQI is " + aqi + ". "
                    + (current.aqi() >= 100
                    ? "That's a risky one for asthma. Stay indoors, keep your inhaler within reach, and skip outdoor exercise for now."
                    : "Conditions look okay for asthma today, though it never hurts to keep an inhaler handy on longer trips out.");
        } else if (q.contains("tomorrow") || q.contains("forecast") || q.contains("predict")
                || q.contains("later") || q.contains("future")) {
            reply = forecastReply(location, current);
        } else if (q.contains("weather") || q.contains("temperature") || q.contains("hot")
                || q.contains("cold") || q.contains("rain") || q.contains("wind")) {
            reply = "Right now it's a mild " + Math.round(current.temperature()) + "°C with "
                    + current.weatherDescription() + ", humidity at " + current.humidity() + "%, wind "
                    + Math.round(current.windSpeed()) + " m/s and " + current.pressure() + " hPa pressure."
                    + (current.rain() > 0 ? " There's " + current.rain() + " mm of rain falling. " : " ") + summary(current);
        } else {
            reply = summary(current);
        }

        return new ChatResponse(reply, current.aqi(), bands.levelFor(current.aqi()));
    }

    private String summary(AirQualityResponse current) {
        String aqi = current.aqi() + " (" + bands.levelFor(current.aqi()) + ")";
        if (current.aqi() >= 150) {
            return "The AQI in this area is " + aqi + " — that's genuinely dangerous. Please avoid outdoor exercise and keep the windows closed.";
        }
        if (current.aqi() >= 100) {
            return "The AQI here is " + aqi + ". If you're in a sensitive group, it's best to limit time outdoors.";
        }
        return "The AQI here is " + aqi + " — the air is lovely and clear, great for most outdoor activity today.";
    }

    private String joggingAdvice(AirQualityResponse current) {
        String aqi = current.aqi() + " (" + bands.levelFor(current.aqi()) + ")";
        if (current.aqi() >= 150) {
            return "Today's AQI is " + aqi + ". Honestly, running outdoors right now isn't worth the risk — "
                    + "the air is dangerous. Try an indoor workout or wait for cleaner air.";
        }
        if (current.aqi() >= 100) {
            return "Today's AQI is " + aqi + ". A run isn't the best idea — keep it really short or train indoors instead.";
        }
        if (current.aqi() >= 50) {
            return "Today's AQI is " + aqi + ". A short, easy run should be fine for most people — just take it easy if you're sensitive.";
        }
        return "Today's AQI is " + aqi + ". Conditions are perfect — go enjoy that run!";
    }

    private String forecastReply(Location location, AirQualityResponse current) {
        PredictionResponse prediction = airQualityService.fetchPrediction(location.getLat(), location.getLon());
        return "Right now the AQI is " + current.aqi() + ". Here's how it's shaping up: +1h = " + prediction.oneHour()
                + ", +6h = " + prediction.sixHours() + ", and tomorrow = " + prediction.tomorrow()
                + ". " + prediction.note();
    }
}
