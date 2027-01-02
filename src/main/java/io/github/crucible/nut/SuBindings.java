package io.github.crucible.nut;

import java.lang.reflect.*;
import java.util.*;
import net.minecraft.world.*;
import net.minecraftforge.common.ForgeChunkManager.Ticket;

/** SU 2.5.12 adapter. Resolve only during a candidate or wake, never on an ordinary tick. */
final class SuBindings {
    static final class Pending extends IllegalStateException {
        private static final long serialVersionUID=1L;
    }
    private final Map<?,?> teams, chunks;
    private final List<Object> active=new ArrayList<>();
    private final Field forced;
    private final Object claims;
    private final Set<Ticket> tickets;
    private final int dim;

    private static Class<?> su(String name) throws ClassNotFoundException {
        return Class.forName("serverutils.data."+name);
    }
    static boolean installed() {
        try { return su("ServerUtilitiesLoadedChunkManager").getField("nutSleepGate").getBoolean(null); }
        catch (ReflectiveOperationException | LinkageError e) { return false; }
    }

    static void refresh() throws ReflectiveOperationException {
        Class<?> c=su("ClaimedChunks");
        Object instance=c.getField("instance").get(null);
        if (instance!=null) c.getMethod("markDirty").invoke(instance);
    }

    SuBindings(WorldServer world, Set<Ticket> tickets) throws ReflectiveOperationException {
        this.tickets=tickets;
        dim=world.provider.dimensionId;
        Class<?> mgr=su("ServerUtilitiesLoadedChunkManager");
        Object manager=mgr.getField("INSTANCE").get(null);
        Field index=mgr.getDeclaredField("chunkTickets");
        index.setAccessible(true);
        chunks=(Map<?,?>)index.get(manager);
        teams=(Map<?,?>)mgr.getField("ticketMap").get(manager);
        Class<?> claim=su("ClaimedChunk");
        forced=claim.getField("forced");
        claims=su("ClaimedChunks").getField("instance").get(null);
        if (!installed() || claims==null || !HashMap.class.isInstance(chunks) || !HashMap.class.isInstance(teams))
            throw new IllegalStateException("Unsupported SU caches");
        Method pos=claim.getMethod("getPos"),team=claim.getMethod("getTeam");
        Method loaded=claim.getMethod("isLoaded"),invalid=claim.getMethod("isInvalid");
        Field dirty=claims.getClass().getDeclaredField("isDirty");
        dirty.setAccessible(true);
        if (dirty.getBoolean(claims)) throw new Pending();
        Method data=claim.getMethod("getData");
        Field qualified=data.getReturnType().getField("canForceChunks");
        Method teamId=team.getReturnType().getMethod("getId");
        Class<?> key=pos.getReturnType();
        Field dimension=key.getField("dim"),x=key.getField("posX"),z=key.getField("posZ");
        Set<Object> covered=new HashSet<>();
        int expected=0;
        for (Ticket ticket:tickets) if (isSu(ticket)) {
            if (ticket.world!=world || !teams.containsValue(ticket) || ticket.isPlayerTicket())
                throw new IllegalStateException("Unknown SU owner");
            expected+=ticket.getChunkList().size();
        }
        for (Object item:(Collection<?>)claims.getClass().getMethod("getAllChunks").invoke(claims)) {
            Object p=pos.invoke(item);
            if (dimension.getInt(p)!=dim) continue;
            boolean authorised=Boolean.TRUE.equals(loaded.invoke(item)) && !Boolean.TRUE.equals(invalid.invoke(item))
                    && qualified.getBoolean(data.invoke(item));
            if (authorised!=Boolean.TRUE.equals(forced.get(item))) throw new Pending();
            if (!authorised) continue;
            Ticket t=(Ticket)chunks.get(p);
            if (t==null || !isSu(t) || !tickets.contains(t) || !covered.add(p)
                    || !Boolean.TRUE.equals(loaded.invoke(item)) || Boolean.TRUE.equals(invalid.invoke(item))
                    || !t.getModData().getString("Team").equals(teamId.invoke(team.invoke(item)))
                    || !t.getChunkList().contains(new ChunkCoordIntPair(x.getInt(p),z.getInt(p))))
                throw new IllegalStateException("SU coverage mismatch");
            active.add(item);
        }
        for (Map.Entry<?,?> e:chunks.entrySet()) {
            if (dimension.getInt(e.getKey())==dim && !covered.contains(e.getKey()))
                throw new IllegalStateException("Stale SU chunk");
        }
        for (Map.Entry<?,?> e:teams.entrySet()) {
            Object k=e.getKey();
            if (k.getClass().getField("dimension").getInt(k)==dim && !tickets.contains(e.getValue()))
                throw new IllegalStateException("Stale SU team");
        }
        if (expected!=active.size()) throw new IllegalStateException("SU coverage count");
    }

    static boolean isSu(Ticket t) { return "serverutilities".equals(t.getModId()); }

    // Only after successful detach. Drop stale runtime references, never change
    // loaded, preDecay, team, claims or permissions. SU re-evaluates on admission.
    void retire() throws IllegalAccessException {
        for (Object item:active) forced.set(item,null);
        chunks.values().removeIf(tickets::contains);
        teams.values().removeIf(tickets::contains);
    }
}