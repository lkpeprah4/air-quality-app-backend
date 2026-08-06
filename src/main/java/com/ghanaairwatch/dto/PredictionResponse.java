package com.ghanaairwatch.dto;

import java.util.List;

// AQI Prediction output. "tomorrow" is +24 hours, "sixHours" is +6 hours and
// "oneHour" is +1 hour. "series" is the hourly model forecast for the next
// 24 hours and "daily" is the same model output averaged per day (7 days,
// the CAMS model's maximum horizon).
public record PredictionResponse(
        int currentAqi,
        double oneHour,
        double sixHours,
        double tomorrow,
        List<PredictionPoint> series,
        List<PredictionPoint> daily,
        String model,
        String note
) {}
