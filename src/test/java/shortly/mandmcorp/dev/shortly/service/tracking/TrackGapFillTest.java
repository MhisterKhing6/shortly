package shortly.mandmcorp.dev.shortly.service.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import shortly.mandmcorp.dev.shortly.dto.response.RiderTrackResponse.TrackPoint;

class TrackGapFillTest {

    private static TrackPoint at(String time) {
        return TrackPoint.builder().lat(5.6).lng(-0.18).gpsTime(time).build();
    }

    @Test
    void phonePointsFillOnlyGapsLongerThanFiveMinutes() {
        List<TrackPoint> tracker = List.of(at("2026-12-01 10:00:00"), at("2026-12-01 10:02:00"), at("2026-12-01 10:30:00"));
        List<TrackPoint> phone = List.of(at("2026-12-01 10:01:00"), at("2026-12-01 10:15:00"), at("2026-12-01 10:40:00"));
        long begin = java.time.LocalDateTime.of(2026, 12, 1, 10, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
        long end = java.time.LocalDateTime.of(2026, 12, 1, 10, 45).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
        List<TrackPoint> merged = RiderTrackingService.fillGaps(tracker, phone, begin, end);
        assertEquals(List.of("2026-12-01 10:00:00", "2026-12-01 10:02:00", "2026-12-01 10:15:00",
                "2026-12-01 10:30:00", "2026-12-01 10:40:00"), merged.stream().map(TrackPoint::getGpsTime).toList());
    }

    @Test
    void noTrackerPointsMeansAllPhonePoints() {
        List<TrackPoint> phone = List.of(at("2026-12-01 10:01:00"), at("2026-12-01 10:02:00"));
        assertEquals(2, RiderTrackingService.fillGaps(List.of(), phone, null, null).size());
    }
}
