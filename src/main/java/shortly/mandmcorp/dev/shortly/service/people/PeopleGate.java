package shortly.mandmcorp.dev.shortly.service.people;

import java.time.LocalDate;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.people.Employee;
import shortly.mandmcorp.dev.shortly.model.people.Exit;
import shortly.mandmcorp.dev.shortly.model.people.LeaveRequest;
import shortly.mandmcorp.dev.shortly.model.people.PeopleSettings;

/**
 * When HR is enabled, these checks run before the fleet check:
 * 1. availability (round 2): leave, suspension, notice past the final day, exit, no access → always 409;
 * 2. training (Part D): controlled skills not signed off → 409 under BLOCK, allowed and logged under WARN.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PeopleGate {

    private final PeopleCore core;

    @Value("${shortly.people.enabled:false}")
    private boolean peopleEnabled;

    /** Emergency switch for training when HR is enabled. */
    @Value("${shortly.people.training-gate:true}")
    private boolean trainingGateEnabled = true;

    public record Result(boolean trainingOverride, List<String> untrained) {}

    /** Message why the rider can't be given work today, or null (no side effects). */
    public String availability(User rider) {
        if (!peopleEnabled) return null;
        Employee e = core.byUserId(rider.getUserId());
        if (e == null) return null;
        LocalDate today = PeopleRules.today();
        LeaveRequest l = core.leaveOn(e.getId(), today);
        Exit x = core.openExit(e.getId());
        return PeopleRules.availabilityProblem(e, today, l == null ? null : l.getType(), l == null ? null : l.getTo(), x == null ? null : x.getFinalDay());
    }

    public Result check(User rider, String overrideReason, String byName) {
        if (!peopleEnabled) return new Result(false, List.of());
        String problem = availability(rider);
        if (problem != null) throw PeopleAccess.conflict(problem);
        Employee e = core.employeeForUser(rider);
        if (e == null || !trainingGateEnabled) return new Result(false, List.of());
        PeopleSettings s = core.settings(e.getCompanyId());
        // The training gate starts once HQ has saved the HR rules, so existing riders aren't all blocked on deploy.
        if (!s.isSaved()) return new Result(false, List.of());
        List<String> untrained = PeopleRules.untrainedControlled(e.getRole(), core.training(e.getId()), PeopleRules.today());
        if (untrained.isEmpty()) return new Result(false, List.of());
        if ("BLOCK".equals(s.getTrainingPolicy())) throw PeopleAccess.conflict(PeopleRules.trainingGateMessage(e.getName(), untrained));
        core.timeline(e, "Given work before sign-off (WARN policy)" + (PeopleRules.blank(overrideReason) ? "" : ": " + overrideReason.trim()), byName);
        log.info("Training gate override for {}: {}", e.getName(), overrideReason);
        return new Result(true, untrained);
    }
}
