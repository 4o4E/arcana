package dev.mcharry.arcana;

import java.util.*;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

final class Profiles extends SavedData {
    final CompoundTag players;
    Profiles() { this(new CompoundTag()); }
    Profiles(CompoundTag data) { players = data; }
    static Profiles of(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(Profiles::new,(tag, lookup)->new Profiles(tag),null),"arcana_players");
    }
    @Override public CompoundTag save(CompoundTag out, HolderLookup.Provider registries) { return out.merge(players); }
    CompoundTag player(UUID id) {
        String key = id.toString();
        if (!players.contains(key)) {
            CompoundTag p = new CompoundTag(); p.putDouble("mana",Catalog.number("mana","max")); p.putInt("pages",1);
            p.put("skills",new CompoundTag()); p.put("slots",new CompoundTag()); players.put(key,p); setDirty();
        }
        return players.getCompound(key);
    }
    static double max(CompoundTag p) { return p.contains("max") ? p.getDouble("max") : Catalog.number("mana","max"); }
    static String slot(CompoundTag p, int page, int slot) { return p.getCompound("slots").getString(page+":"+slot); }
    static boolean bind(CompoundTag p, int page, int slot, String spell) {
        if (page<0 || page>=p.getInt("pages") || slot<0 || slot>=8 || (!spell.isEmpty() && p.getCompound("skills").getInt(spell)<1)) return false;
        var slots = p.getCompound("slots");
        if (!spell.isEmpty()) for(int i=0;i<8;i++) if (spell.equals(slot(p,page,i))) slots.remove(page+":"+i);
        if (spell.isEmpty()) slots.remove(page+":"+slot); else slots.putString(page+":"+slot,spell); return true;
    }
    static void grant(CompoundTag p,String spell,int level) {
        var skills=p.getCompound("skills");
        if (level>0) skills.putInt(spell,level);
        else { skills.remove(spell); var slots=p.getCompound("slots"); for(String key:List.copyOf(slots.getAllKeys())) if (spell.equals(slots.getString(key))) slots.remove(key); }
    }
}
