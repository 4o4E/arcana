package dev.mcharry.arcana;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.*;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.*;
import java.util.*;
import net.minecraft.commands.*;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.*;
import static net.minecraft.commands.Commands.*;

final class Admin {
    static void register(CommandDispatcher<CommandSourceStack> d){var root=literal("arcana").requires(s->s.hasPermission(2));
        root.then(literal("give").then(argument("player",EntityArgument.player()).executes(c->give(c,EntityArgument.getPlayer(c,"player").getUUID()))
            .then(argument("owner",GameProfileArgument.gameProfile()).executes(c->give(c,GameProfileArgument.getGameProfiles(c,"owner").iterator().next().getId())))));
        root.then(literal("skill").then(argument("player",GameProfileArgument.gameProfile()).then(argument("spell",StringArgumentType.word()).suggests((c,b)->SharedSuggestionProvider.suggest(java.util.stream.Stream.concat(Battle.PLAYABLE.stream(),java.util.stream.Stream.of("all")),b)).then(argument("level",IntegerArgumentType.integer(0,20)).executes(c->{String id=StringArgumentType.getString(c,"spell");int level=IntegerArgumentType.getInteger(c,"level");if(!id.equals("all")&&!Battle.PLAYABLE.contains(id))throw error("此版本未开放该法术");return edit(c,p->{for(String spell:id.equals("all")?Battle.PLAYABLE:Set.of(id))Profiles.grant(p,spell,level);});})))));
        root.then(literal("pages").then(argument("player",GameProfileArgument.gameProfile()).then(argument("count",IntegerArgumentType.integer(1,4)).executes(c->edit(c,p->{int n=IntegerArgumentType.getInteger(c,"count");p.putInt("pages",n);p.putInt("page",Math.min(n-1,p.getInt("page")));})))));
        root.then(literal("mana").then(argument("player",GameProfileArgument.gameProfile()).then(argument("value",DoubleArgumentType.doubleArg(0,100000)).executes(c->edit(c,p->p.putDouble("mana",Math.min(Profiles.max(p),DoubleArgumentType.getDouble(c,"value"))))))));
        root.then(literal("npc").then(argument("caster",EntityArgument.entities()).then(argument("spell",StringArgumentType.word()).then(argument("level",IntegerArgumentType.integer(1,20)).executes(c->{String id=StringArgumentType.getString(c,"spell");if(!Battle.PLAYABLE.contains(id))throw error("未知法术");int n=0;for(var ent:EntityArgument.getEntities(c,"caster"))if(ent instanceof Mob m&&n<16){Battle.of(c.getSource().getServer()).cast(m,id,IntegerArgumentType.getInteger(c,"level"));n++;}return n;})))));
        var dummy=literal("testnpc");for(String op:List.of("spawn","pause","resume","remove","status"))dummy.then(literal(op).executes(c->dummy(c,op)));root.then(dummy);d.register(root);
    }
    static CommandSyntaxException error(String msg){return new SimpleCommandExceptionType(Component.literal(msg)).create();}
    static int edit(CommandContext<CommandSourceStack> c,java.util.function.Consumer<net.minecraft.nbt.CompoundTag> change)throws CommandSyntaxException{
        var server=c.getSource().getServer();var store=Profiles.of(server);var targets=GameProfileArgument.getGameProfiles(c,"player");for(var t:targets){change.accept(store.player(t.getId()));store.setDirty();var p=server.getPlayerList().getPlayer(t.getId());if(p!=null)Wire.sync(p);}c.getSource().sendSuccess(()->Component.literal("已更新 Arcana 档案"),true);return targets.size();}
    static int give(CommandContext<CommandSourceStack> c,UUID owner)throws CommandSyntaxException {var p=EntityArgument.getPlayer(c,"player");var wand=Arcana.wand(owner,Profiles.of(p.server).player(owner));if(!p.getInventory().add(wand))throw error("背包已满");c.getSource().sendSuccess(()->Component.literal("已发放星辉魔杖"),true);return 1;}
    static int dummy(CommandContext<CommandSourceStack> c,String op)throws CommandSyntaxException {var src=c.getSource();var battle=Battle.of(src.getServer());var store=Profiles.of(src.getServer());Mob npc=battle.dummy();
        if(op.equals("spawn")){if(store.players.hasUUID("dummy"))throw error("已有测试 NPC");var l=src.getLevel();var h=EntityType.HUSK.create(l);var at=src.getPosition();h.moveTo(at.x,at.y,at.z,src.getRotation().y,src.getRotation().x);h.setNoAi(true);h.setNoGravity(true);h.setInvulnerable(true);h.setPersistenceRequired();h.setCustomName(Component.literal("对波测试 · 阿瓦达"));h.setCustomNameVisible(true);h.addTag("arcana_dummy");if(!l.addFreshEntity(h))throw error("无法生成测试 NPC");store.players.putUUID("dummy",h.getUUID());store.setDirty();battle.s(h).npcMana=1000;battle.nextDummyShot=battle.now+80;}
        else{if(npc==null)throw error("没有已加载的测试 NPC");switch(op){case "pause"->{npc.addTag("arcana_paused");battle.s(npc).chant=null;}case "resume"->{npc.removeTag("arcana_paused");battle.nextDummyShot=battle.now+80;}case "remove"->{npc.discard();store.players.remove("dummy");store.setDirty();}case "status"->{var text="对波测试 NPC · "+(npc.getTags().contains("arcana_paused")?"暂停":"运行")+" · 蓝量 "+Math.round(battle.balance(npc));src.sendSuccess(()->Component.literal(text),false);return 1;}}}src.sendSuccess(()->Component.literal("对波测试 NPC："+op),true);return 1;}
}
