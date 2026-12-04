package shortly.mandmcorp.dev.shortly.service.tracking;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;

import shortly.mandmcorp.dev.shortly.dto.response.RiderLocationResponse;
import shortly.mandmcorp.dev.shortly.dto.response.RiderTrackResponse;
import shortly.mandmcorp.dev.shortly.enums.UserRole;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.repository.UserRepository;
import shortly.mandmcorp.dev.shortly.utils.CurrentUser;

@Service
@lombok.extern.slf4j.Slf4j
public class RiderTrackingService {

    /** Jimi accepts up to 100 IMEIs per location call. */
    private static final int LOCATION_BATCH_SIZE = 100;

    private final UserRepository userRepository;
    private final JimiApiService jimiApiService;
    private final PhoneLocationService phoneLocations;

    /** A tracker gap longer than this is filled with phone points. */
    private static final long TRACK_GAP_MS = 5 * 60_000L;

    public RiderTrackingService(UserRepository userRepository, JimiApiService jimiApiService, PhoneLocationService phoneLocations) {
        this.userRepository = userRepository;
        this.jimiApiService = jimiApiService;
        this.phoneLocations = phoneLocations;
    }

    // A leading '+' in a query param is decoded as ' ' by URL parsers; restore it.
    private String normalizePhone(String phone) {
        if (phone == null) return null;
        return phone.startsWith(" ") ? "+" + phone.trim() : phone.trim();
    }

    /** Rejects (as not-found) if the rider isn't in the logged-in caller's company. */
    private void assertSameCompany(User rider) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String companyId = (auth != null && auth.getPrincipal() instanceof User caller) ? caller.getCompanyId() : null;
        if (!java.util.Objects.equals(rider.getCompanyId(), companyId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found");
        }
    }

    /** Looks up a rider by phone, checking role and (for managers) office scope. */
    public User requireRider(String phoneNumber) {
        User rider = userRepository.findByPhoneNumber(normalizePhone(phoneNumber));
        if (rider == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found");
        }
        assertSameCompany(rider);
        if (rider.getRole() != UserRole.RIDER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "User is not a rider");
        }
        CurrentUser.requireRiderInScope(rider);
        return rider;
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")
    public RiderLocationResponse getRiderLocationByPhone(String phoneNumber) {
        User rider = requireRider(phoneNumber);
        shortly.mandmcorp.dev.shortly.model.fleet.RiderLocationPoint phone = phoneLocations.latest(rider.getUserId());

        if (rider.getDeviceImei() == null || rider.getDeviceImei().isBlank()) {
            if (phone != null) return fromPhone(rider, phone);
            throw new ResponseStatusException(HttpStatusCode.valueOf(422), "Rider has no GPS device assigned and no phone location yet");
        }

        RiderLocationResponse tracker;
        try {
            JsonNode result = jimiApiService.getDeviceLocation(rider.getDeviceImei());
            JsonNode locationNode = extractFirstLocation(result, rider.getDeviceImei());
            tracker = JimiApiService.parseLocationNode(locationNode)
                    .riderId(rider.getUserId())
                    .riderName(rider.getName())
                    .riderPhoneNumber(rider.getPhoneNumber())
                    .deviceImei(rider.getDeviceImei())
                    .source("TRACKER")
                    .build();
        } catch (ResponseStatusException e) {
            if (phone != null) return fromPhone(rider, phone);
            throw e;
        }
        return newest(rider, tracker, phone);
    }

    /** The newer of the tracker fix and the phone fix. */
    private RiderLocationResponse newest(User rider, RiderLocationResponse tracker, shortly.mandmcorp.dev.shortly.model.fleet.RiderLocationPoint phone) {
        if (phone == null) return tracker;
        Long trackerAt = parseUtcMs(tracker == null ? null : tracker.getGpsTime());
        boolean trackerUsable = tracker != null && tracker.getLat() != null && tracker.getLng() != null;
        if (!trackerUsable || trackerAt == null || phone.getAt() > trackerAt) return fromPhone(rider, phone);
        return tracker;
    }

    private RiderLocationResponse fromPhone(User rider, shortly.mandmcorp.dev.shortly.model.fleet.RiderLocationPoint p) {
        return RiderLocationResponse.builder()
                .riderId(rider.getUserId())
                .riderName(rider.getName())
                .riderPhoneNumber(rider.getPhoneNumber())
                .deviceImei(rider.getDeviceImei())
                .lat(p.getLat())
                .lng(p.getLng())
                .speed(p.getSpeed())
                .accuracy(p.getAccuracy())
                .gpsTime(PhoneLocationService.UTC_TIME.format(java.time.Instant.ofEpochMilli(p.getAt())))
                .located(true)
                .source("PHONE")
                .build();
    }

    private static Long parseUtcMs(String time) {
        if (time == null || time.isBlank()) return null;
        try {
            return java.time.LocalDateTime.parse(time.trim(), java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    .toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    private JsonNode extractFirstLocation(JsonNode result, String imei) {
        if (result == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Empty response from tracking API");
        }

        // JIMI returns an array of device location objects
        if (result.isArray() && result.size() > 0) {
            return result.get(0);
        }

        // Some JIMI responses wrap results under the IMEI key directly
        if (result.has(imei)) {
            return result.get(imei);
        }

        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unexpected tracking API response format");
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")
    public RiderTrackResponse getRiderTrack(String phoneNumber, String beginTime, String endTime) {
        return fetchTrack(requireRider(phoneNumber), beginTime, endTime);
    }

    /** Track lookup without the access check; callers must have checked scope already. */
    public RiderTrackResponse fetchTrack(User rider, String beginTime, String endTime) {
        Long begin = parseUtcMs(beginTime), end = parseUtcMs(endTime);
        List<RiderTrackResponse.TrackPoint> phone = begin != null && end != null
                ? phoneLocations.track(rider.getUserId(), begin, end) : List.of();
        if (rider.getDeviceImei() == null || rider.getDeviceImei().isBlank()) {
            if (!phone.isEmpty()) {
                return RiderTrackResponse.builder().riderId(rider.getUserId()).riderName(rider.getName()).trackPoints(phone).build();
            }
            throw new ResponseStatusException(HttpStatusCode.valueOf(422), "Rider has no GPS device assigned and no phone locations for this period");
        }

        JsonNode result = jimiApiService.getDeviceTrack(rider.getDeviceImei(), beginTime, endTime);

        List<RiderTrackResponse.TrackPoint> tracker = new ArrayList<>();
        if (result != null && result.isArray()) {
            result.forEach(node -> tracker.add(JimiApiService.parseTrackPoint(node)));
        }
        List<RiderTrackResponse.TrackPoint> points = fillGaps(tracker, phone, begin, end);

        return RiderTrackResponse.builder()
                .riderId(rider.getUserId())
                .riderName(rider.getName())
                .deviceImei(rider.getDeviceImei())
                .trackPoints(points)
                .build();
    }

    /**
     * Tracker points, plus phone points for any stretch of more than 5 minutes (including the start
     * and end of the period) where the tracker has none. Sorted by time.
     */
    static List<RiderTrackResponse.TrackPoint> fillGaps(List<RiderTrackResponse.TrackPoint> tracker,
            List<RiderTrackResponse.TrackPoint> phone, Long begin, Long end) {
        if (phone.isEmpty()) return tracker;
        List<Long> times = new ArrayList<>();
        for (RiderTrackResponse.TrackPoint p : tracker) {
            Long t = parseUtcMs(p.getGpsTime());
            if (t != null) times.add(t);
        }
        java.util.Collections.sort(times);
        List<RiderTrackResponse.TrackPoint> out = new ArrayList<>(tracker);
        for (RiderTrackResponse.TrackPoint p : phone) {
            Long t = parseUtcMs(p.getGpsTime());
            if (t == null) continue;
            int i = java.util.Collections.binarySearch(times, t);
            if (i >= 0) continue;
            int ins = -i - 1;
            long prev = ins > 0 ? times.get(ins - 1) : (begin != null ? begin - TRACK_GAP_MS - 1 : Long.MIN_VALUE / 2);
            long next = ins < times.size() ? times.get(ins) : (end != null ? end + TRACK_GAP_MS + 1 : Long.MAX_VALUE / 2);
            if (next - prev > TRACK_GAP_MS) out.add(p);
        }
        out.sort(java.util.Comparator.comparing(p -> String.valueOf(p.getGpsTime())));
        return out;
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")
    public Map<String, String> assignDeviceImei(String phoneNumber, String imei) {
        User rider = requireRider(phoneNumber);
        rider.setDeviceImei(imei.trim());
        userRepository.save(rider);
        return Map.of("message", "Device assigned", "deviceImei", rider.getDeviceImei());
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")
    public Map<String, String> removeDevice(String phoneNumber) {
        User rider = requireRider(phoneNumber);
        rider.setDeviceImei(null);
        userRepository.save(rider);
        return Map.of("message", "Device removed");
    }

    /**
     * Live locations for every rider in scope (managers: their office; admins: officeId or all).
     * Riders without a device are included with located=false.
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")
    public List<RiderLocationResponse> getRiderLocations(String officeId) {
        String scopedOffice = CurrentUser.scopedOfficeId(officeId);
        List<User> riders = CurrentUser.ridersInScope(userRepository, scopedOffice);

        Map<String, JsonNode> byImei = new HashMap<>();
        List<String> imeis = riders.stream()
                .map(User::getDeviceImei)
                .filter(imei -> imei != null && !imei.isBlank())
                .distinct()
                .toList();
        for (int i = 0; i < imeis.size(); i += LOCATION_BATCH_SIZE) {
            List<String> batch = imeis.subList(i, Math.min(i + LOCATION_BATCH_SIZE, imeis.size()));
            JsonNode result = jimiApiService.getDevicesLocation(batch);
            if (result != null && result.isArray()) {
                result.forEach(node -> {
                    if (node.has("imei")) byImei.put(node.get("imei").asText(), node);
                });
            } else if (result != null && result.isObject()) {
                batch.forEach(imei -> { if (result.has(imei)) byImei.put(imei, result.get(imei)); });
            }
        }

        List<RiderLocationResponse> out = new ArrayList<>();
        for (User rider : riders) {
            JsonNode node = rider.getDeviceImei() == null ? null : byImei.get(rider.getDeviceImei());
            RiderLocationResponse.RiderLocationResponseBuilder b = node != null
                    ? JimiApiService.parseLocationNode(node)
                    : RiderLocationResponse.builder().located(false);
            RiderLocationResponse tracker = b.riderId(rider.getUserId())
                    .riderName(rider.getName())
                    .riderPhoneNumber(rider.getPhoneNumber())
                    .deviceImei(rider.getDeviceImei())
                    .source(node != null ? "TRACKER" : null)
                    .build();
            shortly.mandmcorp.dev.shortly.model.fleet.RiderLocationPoint phone = phoneLocations.latest(rider.getUserId());
            out.add(node == null ? (phone != null ? fromPhone(rider, phone) : tracker) : newest(rider, tracker, phone));
        }
        return out;
    }

    /** Current position of a rider, or empty if they have no device or the tracker can't be reached. Never throws. */
    public Optional<RiderLocationResponse> tryGetLocation(User rider) {
        if (rider == null || rider.getDeviceImei() == null || rider.getDeviceImei().isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode result = jimiApiService.getDeviceLocation(rider.getDeviceImei());
            RiderLocationResponse location = JimiApiService.parseLocationNode(extractFirstLocation(result, rider.getDeviceImei())).build();
            if (location.getLat() == null || location.getLng() == null) return Optional.empty();
            return Optional.of(location);
        } catch (Exception e) {
            log.warn("Could not read GPS position for rider {}: {}", rider.getUserId(), e.getMessage());
            return Optional.empty();
        }
    }
}
