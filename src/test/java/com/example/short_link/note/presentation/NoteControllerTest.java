package com.example.short_link.note.presentation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.short_link.common.federation.RemoteHistory;
import com.example.short_link.common.federation.RemoteThreads;
import com.example.short_link.note.application.read.NoteFeedView;
import com.example.short_link.note.application.read.NoteQueryService;
import com.example.short_link.note.application.read.NoteThreadView;
import com.example.short_link.note.application.read.NoteView;
import com.example.short_link.note.application.read.NoteViewFixtures;
import com.example.short_link.note.application.read.PageAsk;
import com.example.short_link.note.application.write.NoteComposer;
import com.example.short_link.note.application.write.NoteDrafts;
import com.example.short_link.note.application.write.NoteFeedSettingsService;
import com.example.short_link.note.application.write.NoteImages;
import com.example.short_link.note.application.write.NoteInteractions;
import com.example.short_link.note.application.write.NoteThreadControls;
import com.example.short_link.note.application.write.RoomNoteErasures;
import com.example.short_link.note.exception.NoteErrorCode;
import com.example.short_link.note.exception.NoteException;
import com.example.short_link.testsupport.KurlWebMvcTest;
import com.example.short_link.testsupport.WebMvcSecurityTestConfig;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@KurlWebMvcTest(controllers = {NoteController.class, NoteExceptionHandler.class})
class NoteControllerTest {

  @Autowired private MockMvc mvc;
  @MockitoBean private NoteQueryService query;
  @MockitoBean private NoteComposer composer;
  @MockitoBean private NoteInteractions interactions;
  @MockitoBean private NoteThreadControls threads;
  @MockitoBean private RoomNoteErasures erasures;
  @MockitoBean private NoteImages images;
  @MockitoBean private NoteFeedSettingsService feedSettings;
  @MockitoBean private RemoteHistory remoteHistory;
  @MockitoBean private RemoteThreads remoteThreads;

  @Test
  void anAccountElsewhereHasItsHistoryFilledInBeforeItsFirstPageOnly() throws Exception {
    when(query.byRemoteActor(eq(7L), eq(42L), any()))
        .thenReturn(new NoteFeedView(List.of(), 0, false));

    mvc.perform(
            get("/api/v1/federation/accounts/42/notes")
                .header(WebMvcSecurityTestConfig.USER_ID_HEADER, "7"))
        .andExpect(status().isOk());
    verify(remoteHistory).fillIn(42L, 7L);

    mvc.perform(
            get("/api/v1/federation/accounts/42/notes?page=1")
                .header(WebMvcSecurityTestConfig.USER_ID_HEADER, "7"))
        .andExpect(status().isOk());
    verify(remoteHistory, times(1)).fillIn(any(), any());
    verify(query).byRemoteActor(7L, 42L, new PageAsk(1, 20));
  }

  @Test
  void openingANoteFromElsewhereSaysSoAndOpeningOneWrittenHereDoesNot() throws Exception {
    when(query.thread(any(), eq(5L), eq(NoteQueryService.MAX_REPLIES)))
        .thenReturn(thread(NoteViewFixtures.fromElsewhere(5L)));
    when(query.thread(any(), eq(6L), eq(NoteQueryService.MAX_REPLIES)))
        .thenReturn(thread(NoteViewFixtures.note(6L, "hi", null, null, 0L)));

    mvc.perform(get("/api/v1/public/notes/5")).andExpect(status().isOk());
    mvc.perform(get("/api/v1/public/notes/6")).andExpect(status().isOk());

    verify(remoteThreads).opened(5L);
    verify(remoteThreads, times(1)).opened(any());
  }

  private static NoteThreadView thread(NoteView note) {
    return new NoteThreadView(note, null, List.of(), List.of(), null, 0, false, null);
  }

  @Test
  void aNoteErrorKeepsItsStatusAndCode() throws Exception {
    when(query.thread(any(), eq(9L), eq(NoteQueryService.MAX_REPLIES)))
        .thenThrow(new NoteException(NoteErrorCode.NOTE_NOT_FOUND, 9L));

    mvc.perform(get("/api/v1/public/notes/9"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOTE_NOT_FOUND"));
  }

  @Test
  void moreThanFourImagesIsRejectedBeforeTheService() throws Exception {
    mvc.perform(
            post("/api/v1/notes")
                .header(WebMvcSecurityTestConfig.USER_ID_HEADER, "7")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"body\":\"x\",\"images\":[{\"key\":\"a\"},{\"key\":\"b\"},{\"key\":\"c\"},"
                        + "{\"key\":\"d\"},{\"key\":\"e\"}]}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void theOriginalBodyOnlyRequestStillCreatesANote() throws Exception {
    when(composer.create(any(), eq(NoteDrafts.draft("hi").build()))).thenReturn(null);

    mvc.perform(
            post("/api/v1/notes")
                .header(WebMvcSecurityTestConfig.USER_ID_HEADER, "7")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"hi\"}"))
        .andExpect(status().isCreated());
  }
}
