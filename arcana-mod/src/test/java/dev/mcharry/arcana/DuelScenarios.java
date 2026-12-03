package dev.mcharry.arcana;

/** Replay tick-boundary outcomes that depend on evaluating both casters in the same server tick. */
public final class DuelScenarios {
    static class Side implements Duel.Participant {
        boolean holds=true; double mana=100, cost=1; int pushes;
        public boolean holding(){return holds;}
        public boolean payPulse(){mana=Math.max(0,mana-cost);return mana>1e-8;}
        public int confirmedPushes(){int n=pushes;pushes=0;return n;}
    }
    static void check(boolean b){if(!b)throw new AssertionError();}
    static Duel attract(Side a,Side b){var duel=new Duel(20,2);double oldA=a.mana,oldB=b.mana;for(int i=0;i<20;i++)check(duel.advance(a,b)==Duel.Result.ACTIVE);check(a.mana==oldA&&b.mana==oldB&&duel.fraction==.5);return duel;}
    public static void main(String[] args){
        var a=new Side();var b=new Side();var d=attract(a,b);a.holds=b.holds=false;check(d.advance(a,b)==Duel.Result.DRAW&&a.mana==100&&b.mana==100);
        a=new Side();b=new Side();d=attract(a,b);b.holds=false;check(d.advance(a,b)==Duel.Result.A&&a.mana==100);
        a=new Side();b=new Side();a.mana=1;b.mana=b.cost=1.3;d=attract(a,b);check(d.advance(a,b)==Duel.Result.DRAW&&a.mana==0&&b.mana==0);
        a=new Side();b=new Side();b.cost=1.3;d=attract(a,b);a.pushes=b.pushes=5;check(d.advance(a,b)==Duel.Result.ACTIVE&&d.fraction==.5&&a.mana==99&&b.mana==98.7);a.pushes=12;check(d.advance(a,b)==Duel.Result.ACTIVE&&Math.abs(d.fraction-.98)<1e-8&&a.mana==99);a.pushes=1;check(d.advance(a,b)==Duel.Result.A&&a.mana==98);
        a=new Side();b=new Side();d=attract(a,b);b.pushes=13;check(d.advance(a,b)==Duel.Result.B);
        System.out.println("PASS: attraction, simultaneous withdrawal, unilateral withdrawal, simultaneous depletion, borrowed pulses, offsetting pushes and both edges");
    }
}
