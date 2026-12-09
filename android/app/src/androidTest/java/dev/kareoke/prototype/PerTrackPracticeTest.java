package dev.kareoke.prototype;

import static org.junit.Assert.*;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import android.content.Context;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PerTrackPracticeTest {
    @Test public void switchAwayAndBackRetainsDistinctLoopAndParameters() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        LibraryDatabase database=LibraryDatabase.get(context); LibraryDao dao=database.libraryDao();
        String a=UUID.randomUUID().toString(), b=UUID.randomUUID().toString();
        TrackEntity ta=new TrackEntity(a,a,"A","A",null,"tracks/a.flac","flac",44100,2,500000,10,1);
        TrackEntity tb=new TrackEntity(b,b,"B","B",null,"tracks/b.flac","flac",44100,2,500000,10,2);
        dao.insertTrack(ta); dao.insertTrack(tb);
        dao.putPracticeState(new PracticeStateEntity(1,a,0,0,1,false,0,0,0,0,0,1));
        LibraryRepository repo=new LibraryRepository(context);
        try {
            repo.savePracticeState(ta,33000,-3,0.85,true,22050,88200,4410,250,0,0.70,true);
            select(repo,b);
            repo.savePracticeState(tb,7000,2,1.1,false,10000,50000,0,0,0,1.0,false);
            LibraryRepository.CurrentTrack result=select(repo,a);
            assertEquals(-3.0,result.state.semitones,0.0001);
            assertEquals(0.85,result.state.speed,0.0001);
            assertTrue(result.state.loopEnabled);
            assertEquals(22050,result.state.loopStartFrame);
            assertEquals(88200,result.state.loopEndFrame);
            assertEquals(0.70,result.state.accompanimentMix,0.0001);
            assertTrue(result.state.vocalSolo);
            result=select(repo,b);
            assertEquals(2.0,result.state.semitones,0.0001);
            assertEquals(1.1,result.state.speed,0.0001);
            assertFalse(result.state.loopEnabled);
            assertEquals(50000,result.state.loopEndFrame);
            assertEquals(1.0,result.state.accompanimentMix,0.0001);
            assertFalse(result.state.vocalSolo);
        } finally { repo.close(); dao.deleteTrack(a); dao.deleteTrack(b); }
    }
    @Test public void phoneImportPreservesExistingSyncedLyrics() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        LibraryDatabase database=LibraryDatabase.get(context); LibraryDao dao=database.libraryDao();
        String id=UUID.randomUUID().toString();
        TrackEntity track=new TrackEntity(id,id,"fixture","fixture",null,"tracks/fixture.flac","flac",44100,2,100000,10,1);
        dao.insertTrack(track);
        dao.putLyrics(new LyricsEntity(id,"lrc","[00:01.00]original",0,7,"sync",3,1));
        LibraryRepository repo=new LibraryRepository(context);
        try {
            LibraryRepository.SyncedLyricsResult conflict=repo.importPhoneLyricsBlocking(track,"[00:01.00]different", "[00:01.000]different");
            assertTrue(conflict.conflict);
            assertEquals("[00:01.00]original",dao.getLyrics(id).rawText);
            assertEquals(7,dao.getLyrics(id).revision);
            LibraryRepository.SyncedLyricsResult same=repo.importPhoneLyricsBlocking(track,"[00:01.00]original", "[00:01.000]original");
            assertFalse(same.conflict);
            assertEquals(7,dao.getLyrics(id).revision);
        } finally {repo.close();dao.deleteTrack(id);}
    }

    private static LibraryRepository.CurrentTrack select(LibraryRepository repo,String id) throws Exception {
        CountDownLatch done=new CountDownLatch(1); AtomicReference<LibraryRepository.CurrentTrack> result=new AtomicReference<>(); AtomicReference<String> error=new AtomicReference<>();
        repo.selectTrack(id,new LibraryRepository.Callback<>() {
            public void onResult(LibraryRepository.CurrentTrack value){result.set(value);done.countDown();}
            public void onError(String message){error.set(message);done.countDown();}
        });
        assertTrue("selection timed out",done.await(10,TimeUnit.SECONDS));
        assertNull(error.get()); assertNotNull(result.get()); return result.get();
    }
}
