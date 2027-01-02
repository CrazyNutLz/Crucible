package io.github.crucible.nut;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public final class PrivateSleepTest {
    private static void require(boolean ok) { if (!ok) throw new AssertionError(); }
    private static boolean feed(ChurnWindow w,int n,long key,long ms,boolean empty) {
        boolean hit=false;
        for (int t=0;t<n;t++) {
            if (t%3==0) w.event(key,false);
            if (t%3==1) w.event(key,true);
            hit |= w.step((t%3==0?ms:3)*1000000L,empty);
        }
        return hit;
    }

    public static void main(String[] args) throws Exception {
        ChurnWindow w=new ChurnWindow();
        require(!feed(w,600,1,450,false));
        require(!feed(w,600,1,12,true));
        require(!feed(w,120,1,450,true));
        require(!feed(w,60,2,450,true));
        require(!feed(w,60,1,450,true));
        w.reset();
        for (int i=0;i<360;i++) require(!w.step(250000000L,true));
        for (int i=0;i<300;i++) {
            w.event(i,false); w.event(i,true);
            require(!w.step(200000000L,true));
        }
        for (int i=0;i<=4096;i++) w.event(i,false);
        require(!w.step(500000000L,true));
        require(!feed(w,120,1,450,true));
        require(!w.step(5000,false));
        require(!feed(w,120,1,450,true));
        require(feed(w,60,1,450,true));
        w.reset();
        // A busy dimension with coincidental reloads elsewhere must not heat up a cold winner.
        for (int t=0;t<240;t++) {
            if (t%4==0) { w.event(1,false); w.event(1,true); }
            if (t%4==2) { w.event(t+10,false); w.event(t+10,true); }
            require(!w.step(t%4==2 ? 200000000L : 1000000L,true));
        }
        SleepPolicy policy=new SleepPolicy("all-private","","77,78",30);
        require(policy.accepts(1300) && !policy.canPause(77) && !policy.accepts(1));
        policy.completed(1);
        require(!policy.available(30000000000L) && policy.available(30000000001L));
        try { new SleepPolicy("all-private","","2,bad",30); throw new AssertionError(); }
        catch (IllegalArgumentException ok) {}
        Path dir=Files.createTempDirectory("sleep-test-");
        Path p=dir.resolve("state");
        Path ticket=dir.resolve("forcedchunks.dat");
        Files.write(ticket,new byte[]{1,2,3});
        try {
            Set<SleepRecord.Anchor> samples=new HashSet<>();
            samples.add(new SleepRecord.Anchor(-33,0,45));
            samples.add(new SleepRecord.Anchor(11,255,-17));
            SleepRecord.write(p,234,samples);
            require(samples.equals(SleepRecord.read(p,234)));
            Files.write(ticket,new byte[]{3});
            try { SleepRecord.read(p,234); throw new AssertionError(); } catch (IOException ok) {}
            Files.write(ticket,new byte[]{1,2,3});
            try { SleepRecord.read(p,235); throw new AssertionError(); } catch (IOException ok) {}
            try { SleepRecord.write(p,234,samples); throw new AssertionError(); } catch (IOException ok) {}
            byte[] data=Files.readAllBytes(p);
            data[data.length-1]^=1;
            Files.write(p,data);
            try { SleepRecord.read(p,234); throw new AssertionError(); } catch (IOException ok) {}
            Files.write(p,Arrays.copyOf(data,8));
            try { SleepRecord.read(p,234); throw new AssertionError(); } catch (IOException ok) {}
            Files.delete(p);
            samples.clear();
            for(int i=0;i<512;i++) samples.add(new SleepRecord.Anchor(i,30,10,true));
            SleepRecord.write(p,234,samples,true);
            require(SleepRecord.load(p,234).su && SleepRecord.read(p,234).equals(samples));
            Files.delete(p);
            samples.add(new SleepRecord.Anchor(512,30,10,true));
            try { SleepRecord.write(p,234,samples,true); throw new AssertionError(); } catch (IOException ok) {}
            SleepRecord.write(p,234,Collections.<SleepRecord.Anchor>emptySet(),true);
            require(SleepRecord.load(p,234).anchors.isEmpty());
        } finally { Files.deleteIfExists(p); Files.deleteIfExists(ticket); Files.deleteIfExists(dir); }
        System.out.println("OK detector, capacity, occupancy, continuity, recovery identity and corruption");
    }
}