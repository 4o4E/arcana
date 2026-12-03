package dev.mcharry.arcana;

/** Server tick order is part of the game: settle both sides before choosing a winner. */
final class Duel {
    enum Result { ACTIVE, A, B, DRAW }
    interface Participant { boolean holding(); boolean payPulse(); int confirmedPushes(); }
    int age;
    double fraction=.5;
    final int attraction, interval;
    Duel(int attraction,int interval){this.attraction=attraction;this.interval=interval;}
    private static Result settle(boolean a, boolean b){return a==b?Result.DRAW:a?Result.A:Result.B;}
    Result advance(Participant a,Participant b){
        if(++age<=attraction)return Result.ACTIVE;
        boolean left=a.holding(),right=b.holding();
        if(!left||!right)return settle(left,right);
        if((age-attraction-1)%interval==0){left=a.payPulse();right=b.payPulse();if(!left||!right)return settle(left,right);}
        fraction=Math.clamp(fraction+.04*(a.confirmedPushes()-b.confirmedPushes()),0,1);
        return fraction>=.99?Result.A:fraction<=.01?Result.B:Result.ACTIVE;
    }
}
