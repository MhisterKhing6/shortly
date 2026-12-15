package shortly.mandmcorp.dev.shortly.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Optional;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import shortly.mandmcorp.dev.shortly.dto.request.LocationRequest;
import shortly.mandmcorp.dev.shortly.dto.request.OfficeRequest;
import shortly.mandmcorp.dev.shortly.exceptions.EntityAlreadyExist;
import shortly.mandmcorp.dev.shortly.model.*;
import shortly.mandmcorp.dev.shortly.repository.*;
import shortly.mandmcorp.dev.shortly.service.office.impl.OfficeServiceImplementation;
import shortly.mandmcorp.dev.shortly.utils.*;

@ExtendWith(MockitoExtension.class)
class OfficeCompanyTest {
    @Mock LocationRepository locations;
    @Mock OfficeRepository offices;
    @Mock OfficeMapper mapper;
    @Mock DeliveryLocationValidator validator;
    @InjectMocks OfficeServiceImplementation service;

    private void signIn(String company) {
        User user = User.builder().companyId(company).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void locationNameOnlyConflictsWithinCompany() {
        LocationRequest request = new LocationRequest();
        request.setName("Accra");
        when(locations.existsByCompanyIdAndName("A", "Accra")).thenReturn(false);
        when(locations.existsByCompanyIdAndName("B", "Accra")).thenReturn(true);
        when(locations.save(any(Location.class))).thenAnswer(call -> call.getArgument(0));

        signIn("A");
        service.addLocation(request);
        verify(locations).existsByCompanyIdAndName("A", "Accra");
        verify(locations).save(argThat(location -> "A".equals(location.getCompanyId())));
        signIn("B");
        assertThrows(EntityAlreadyExist.class, () -> service.addLocation(request));
    }

    @Test
    void officeNameOnlyConflictsWithinCompanyAtSameLocation() {
        Location location = new Location();
        OfficeRequest request = new OfficeRequest();
        request.setLocationId("shared");
        request.setName("Central");
        when(locations.findById("shared")).thenReturn(Optional.of(location));
        when(offices.existsByCompanyIdAndNameAndLocation("A", "Central", location)).thenReturn(false);
        when(offices.existsByCompanyIdAndNameAndLocation("B", "Central", location)).thenReturn(true);
        Office office = new Office();
        when(mapper.toEntity(request)).thenReturn(office);
        when(offices.save(office)).thenReturn(office);

        signIn("A");
        service.addOffice(request);
        verify(offices).existsByCompanyIdAndNameAndLocation("A", "Central", location);
        assertEquals("A", office.getCompanyId());
        signIn("B");
        assertThrows(EntityAlreadyExist.class, () -> service.addOffice(request));
    }
}
