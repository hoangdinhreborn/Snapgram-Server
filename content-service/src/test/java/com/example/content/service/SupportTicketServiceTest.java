package com.example.content.service;

import org.junit.jupiter.params.ParameterizedTest;
import com.example.content.client.AuthServiceClient;
import com.example.content.dto.ticket.CreateSupportTicketRequest;
import com.example.content.dto.ticket.ReplySupportTicketRequest;
import com.example.content.entity.*;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.repository.SupportTicketRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SupportTicketServiceTest {
    @Mock SupportTicketRepository ticketRepository;
    @Mock AuthServiceClient authServiceClient;
    @InjectMocks SupportTicketService service;

    private final UUID ownerId = UUID.randomUUID();
    private final UUID responderId = UUID.randomUUID();
    private final UUID ticketId = UUID.randomUUID();

    @Test
    void createsOpenTicketWithTrimmedTextAndDefaultPriority() {
        var request = new CreateSupportTicketRequest();
        request.setCategory(SupportTicketCategory.TECHNICAL_ISSUE);
        request.setSubject("  Cannot upload ");
        request.setDescription("  Upload stops after selection ");
        when(ticketRepository.save(any())).thenAnswer(invocation -> {
            SupportTicket ticket = invocation.getArgument(0);
            ticket.setId(ticketId);
            return ticket;
        });

        var response = service.createTicket(ownerId, request);

        assertThat(response.getUserId()).isEqualTo(ownerId.toString());
        assertThat(response.getCategory()).isEqualTo(SupportTicketCategory.TECHNICAL_ISSUE);
        assertThat(response.getSubject()).isEqualTo("Cannot upload");
        assertThat(response.getDescription()).isEqualTo("Upload stops after selection");
        assertThat(response.getStatus()).isEqualTo(SupportTicketStatus.OPEN);
        assertThat(response.getPriority()).isEqualTo(SupportTicketPriority.NORMAL);
        assertThat(response.getAttachments()).isEmpty();
    }

    @Test
    void rejectsMissingUserBeforePersistingTicket() {
        assertThatThrownBy(() -> service.createTicket(null, new CreateSupportTicketRequest()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("User ID must not be null");
        verifyNoInteractions(ticketRepository, authServiceClient);
    }

    @Test
    void hidesTicketDetailsFromOtherUsers() {
        when(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket()));

        assertThatThrownBy(() -> service.getMyTicketDetail(responderId, ticketId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Ticket not found or access denied");
        verifyNoInteractions(authServiceClient);
    }

    @Test
    void ownerListStillReturnsTicketsWhenProfileEnrichmentFails() {
        var pageable = PageRequest.of(0, 2);
        when(ticketRepository.findByUserIdOrderByCreatedAtDesc(ownerId, pageable))
                .thenReturn(new PageImpl<>(List.of(ticket()), pageable, 5));
        when(authServiceClient.getUserSummary(ownerId)).thenThrow(new IllegalStateException("auth unavailable"));

        var page = service.getMyTickets(ownerId, pageable);

        assertThat(page.getTotalElements()).isEqualTo(5);
        assertThat(page.getContent()).singleElement().satisfies(response -> {
            assertThat(response.getId()).isEqualTo(ticketId.toString());
            assertThat(response.getUserUsername()).isNull();
        });
    }

    @Test
    void adminListKeepsPageCoordinatesAndForcesNewestFirst() {
        var expected = PageRequest.of(2, 5, Sort.Direction.DESC, "createdAt");
        when(ticketRepository.findAll(org.mockito.ArgumentMatchers.<Specification<SupportTicket>>any(), eq(expected)))
                .thenReturn(Page.empty(expected));

        var response = service.getAdminTickets(SupportTicketStatus.OPEN, null, null,
                PageRequest.of(2, 5, Sort.Direction.ASC, "subject"));

        assertThat(response.getPageable()).isEqualTo(expected);
        assertThat(response).isEmpty();
    }

    @Test
    void replyDefaultsToResolvedAndRecordsResponderAndResolutionTime() {
        var ticket = ticket();
        stubUpdate(ticket);
        var request = new ReplySupportTicketRequest();
        request.setReply("  Please retry now  ");
        var before = Instant.now();

        var response = service.replyTicket(responderId, ticketId, request);

        assertThat(response.getAdminReply()).isEqualTo("Please retry now");
        assertThat(response.getResponderId()).isEqualTo(responderId.toString());
        assertThat(response.getStatus()).isEqualTo(SupportTicketStatus.RESOLVED);
        assertThat(response.getResolvedAt()).isBetween(before, Instant.now());
        verify(ticketRepository).save(ticket);
    }

    @Test
    void statusChangesSetResolutionTimeOnlyForTerminalStatuses() {
        var ticket = ticket();
        stubUpdate(ticket);

        var inProgress = service.updateTicketStatus(responderId, ticketId, SupportTicketStatus.IN_PROGRESS);
        var closed = service.updateTicketStatus(responderId, ticketId, SupportTicketStatus.CLOSED);

        assertThat(inProgress.getStatus()).isEqualTo(SupportTicketStatus.IN_PROGRESS);
        assertThat(inProgress.getResolvedAt()).isNull();
        assertThat(closed.getStatus()).isEqualTo(SupportTicketStatus.CLOSED);
        assertThat(closed.getResolvedAt()).isNotNull();
        assertThat(closed.getResponderId()).isEqualTo(responderId.toString());
    }

    private SupportTicket ticket() {
        return SupportTicket.builder().id(ticketId).userId(ownerId).subject("Cannot upload").build();
    }

    private void stubUpdate(SupportTicket ticket) {
        when(ticketRepository.findById(ticketId)).thenReturn(Optional.of(ticket));
        when(ticketRepository.save(ticket)).thenReturn(ticket);
    }

    @ParameterizedTest
    @EnumSource(value = SupportTicketStatus.class, names = {"CLOSED", "IN_PROGRESS"})
    void replyUsesRequestedStatusAndSetsResolutionTimestampOnlyForTerminalReply(SupportTicketStatus status) {
        var ticket = ticket();
        stubUpdate(ticket);
        var request = new ReplySupportTicketRequest();
        request.setReply("Checking");
        request.setStatus(status);

        var response = service.replyTicket(responderId, ticketId, request);

        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getAdminReply()).isEqualTo("Checking");
        assertThat(response.getResponderId()).isEqualTo(responderId.toString());
        assertThat(response.getResolvedAt() != null).isEqualTo(status == SupportTicketStatus.CLOSED);
        verify(ticketRepository).save(ticket);
    }

    @Test
    void missingTicketCannotBeReadOrUpdatedByAdmin() {
        assertThatThrownBy(() -> service.getAdminTicketDetail(ticketId))
                .isInstanceOf(ContentNotFoundException.class).hasMessageContaining(ticketId.toString());
        assertThatThrownBy(() -> service.updateTicketStatus(responderId, ticketId, SupportTicketStatus.RESOLVED))
                .isInstanceOf(ContentNotFoundException.class).hasMessageContaining(ticketId.toString());

        verify(ticketRepository, never()).save(any());
        verifyNoInteractions(authServiceClient);
    }
}
