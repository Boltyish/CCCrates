package cc.rewards;

import java.time.*;
import java.util.*;

public final class ScaffoldTest {
    static int checks;
    static void check(boolean condition, String message) { checks++; if (!condition) throw new AssertionError(message); }
    static void rejects(Runnable f) { try { f.run(); } catch (IllegalArgumentException expected) { checks++; return; } throw new AssertionError("Expected rejection"); }
    public static void main(String[] args) {
        UUID account=UUID.randomUUID(), other=UUID.randomUUID(), overworld=UUID.randomUUID(), nether=UUID.randomUUID(), end=UUID.randomUUID(), island=UUID.randomUUID(), lobby=UUID.randomUUID(), backrooms=UUID.randomUUID();
        var s = new RealmGate.Binding(RewardRealm.SURVIVAL, "survival-group");
        var o = new RealmGate.Binding(RewardRealm.ONEBLOCK, "oneblock-group");
        Map<UUID, RealmGate.Binding> worlds=Map.of(overworld,s,nether,s,end,s,island,o);
        var gate = new RealmGate(worlds, Set.of(RewardRealm.SURVIVAL), Set.of(lobby,backrooms));
        var both = new RealmGate(worlds, Set.of(RewardRealm.SURVIVAL,RewardRealm.ONEBLOCK), Set.of(lobby,backrooms));
        var survival = new RealmGate.Scope(account, RewardRealm.SURVIVAL);
        var oneblock = new RealmGate.Scope(account, RewardRealm.ONEBLOCK);
        for(UUID w: List.of(overworld, nether, end)) {
            var c = new RealmGate.Context(account,w,"survival-group",true,true,true);
            check(gate.mayRedeem(c,survival),"Survival dimension must work");
            check(!both.mayRedeem(c,oneblock),"No island rewards in survival");
        }
        var ic = new RealmGate.Context(account,island,"oneblock-group",true,true,true);
        check(!gate.mayRedeem(ic,oneblock),"OneBlock disabled by default");
        check(both.mayRedeem(ic,oneblock),"Enabled isolated OneBlock works");
        check(!both.mayRedeem(ic,survival),"No Survival redemption in OneBlock");
        for(UUID w: List.of(lobby,backrooms,UUID.randomUUID())) {
            var c=new RealmGate.Context(account,w,"survival-group",true,true,true);
            check(!both.mayRedeem(c,survival) && !both.mayRedeem(c,oneblock),"Unknown/guarded world denied");
        }
        check(gate.scope(new RealmGate.Context(account,overworld,"survival-group",false,true,true)).isEmpty(),"Unauthenticated denied");
        check(gate.scope(new RealmGate.Context(account,overworld,"survival-group",true,false,true)).isEmpty(),"Transition denied");
        check(gate.scope(new RealmGate.Context(account,overworld,"survival-group",true,true,false)).isEmpty(),"Ineligible state denied");
        check(gate.scope(new RealmGate.Context(account,overworld,null,true,true,true)).isEmpty(),"Unverified group denied");
        check(gate.scope(new RealmGate.Context(account,overworld,"oneblock-group",true,true,true)).isEmpty(),"Wrong group denied");
        check(!gate.mayRedeem(new RealmGate.Context(other,overworld,"survival-group",true,true,true),survival),"Wrong account denied");
        rejects(()->new RealmGate(Map.of(lobby,s),Set.of(RewardRealm.SURVIVAL),Set.of(lobby)));
        rejects(()->new RealmGate(Map.of(overworld,s,island,new RealmGate.Binding(RewardRealm.ONEBLOCK,"survival-group")),Set.of(RewardRealm.SURVIVAL),Set.of()));
        for(int slot=0;slot<100;slot++) {
            Set<Integer> seen=new HashSet<>();
            for(int week=0;week<100;week++) seen.add(WeeklyRotation.rotation(week,slot));
            check(seen.size()==100,"Each player sees all rotations");
            check(WeeklyRotation.rotation(0,slot)==WeeklyRotation.rotation(100,slot),"Cycle repeats");
        }
        for(int week=0;week<100;week++) {
            Set<Integer> seen=new HashSet<>();
            for(int slot=0;slot<100;slot++) seen.add(WeeklyRotation.rotation(week,slot));
            check(seen.size()==100,"Distinct simultaneous rotations");
        }
        var epoch=LocalDate.of(2026,12,7);
        check(WeeklyRotation.weekIndex(epoch,Instant.parse("2026-12-14T07:59:59Z"))==0,"Sunday before midnight");
        check(WeeklyRotation.weekIndex(epoch,Instant.parse("2026-12-14T08:00:00Z"))==1,"Monday boundary");
        check(WeeklyRotation.isUnlocked(7,Instant.parse("2026-12-13T15:00:00Z")),"Sunday unlock");
        check(!WeeklyRotation.isUnlocked(7,Instant.parse("2026-12-12T15:00:00Z")),"Saturday locked");
        check(WeeklyRotation.weekIndex(LocalDate.of(2027,3,8),Instant.parse("2027-03-15T07:00:00Z"))==1,"DST boundary");
        System.out.println("PASS: "+checks+" policy and schedule checks (no Bukkit or live server tests)");
    }
}
