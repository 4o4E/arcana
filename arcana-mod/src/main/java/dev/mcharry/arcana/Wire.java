package dev.mcharry.arcana;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

final class Wire {
    enum Op { BASIC, CAST, HOLD, RELEASE, PUSH, DEPTH, PAGE, BIND }
    record Input(Op op,int page,int slot,String spell) implements CustomPacketPayload {
        static final Type<Input> ID=new Type<>(Arcana.id("input"));
        static final StreamCodec<RegistryFriendlyByteBuf,Input> CODEC=StreamCodec.of((b,p)->{b.writeEnum(p.op);b.writeByte(p.page);b.writeByte(p.slot);b.writeUtf(p.spell,48);},b->new Input(b.readEnum(Op.class),b.readByte(),b.readByte(),b.readUtf(48)));
        public Type<Input> type(){return ID;}
    }
    record State(CompoundTag data) implements CustomPacketPayload {
        static final Type<State> ID=new Type<>(Arcana.id("state"));
        static final StreamCodec<RegistryFriendlyByteBuf,State> CODEC=StreamCodec.of((b,p)->b.writeNbt(p.data),b->new State(b.readNbt()));
        public Type<State> type(){return ID;}
    }
    // Written exclusively by a clientbound handler; no client classes are linked on a dedicated server.
    static CompoundTag mine=new CompoundTag();
    static boolean focusing;
    static void register(RegisterPayloadHandlersEvent e) {
        var r=e.registrar("1");
        r.playToClient(State.ID,State.CODEC,(msg,ctx)->{mine=msg.data; focusing=mine.getBoolean("holdAction");});
        r.playToClient(Visuals.Beam.ID,Visuals.Beam.CODEC,(msg,ctx)->Lightning.add(msg));
        r.playToServer(Input.ID,Input.CODEC,(msg,ctx)->{
            var p=(ServerPlayer)ctx.player(); var battle=Battle.of(p.server);
            if(msg.op==Op.RELEASE){battle.releaseHold(p);return;}
            if(!p.isAlive() || p.isSpectator() || Arcana.owner(p.getMainHandItem())==null) return;
            var store=Profiles.of(p.server);var profile=store.player(p.getUUID());
            switch(msg.op){
                case PAGE -> {if(msg.page>=0 && msg.page<profile.getInt("pages")){profile.putInt("page",msg.page);store.setDirty();sync(p);}}
                case BIND -> {if(Profiles.bind(profile,msg.page,msg.slot,msg.spell)){store.setDirty();sync(p);}}
                case BASIC -> battle.cast(p,"basic",1);
                case CAST -> {if(msg.slot<0||msg.slot>=8||msg.page!=profile.getInt("page"))return; String id=Profiles.slot(profile,msg.page,msg.slot); int lv=profile.getCompound("skills").getInt(id); if(lv>0)battle.cast(p,id,lv);else Arcana.message(p,"预设空位");}
                case HOLD -> battle.hold(p);
                case PUSH -> battle.push(p);
                case DEPTH -> battle.scroll(p,Integer.signum(msg.slot));
            }
        });
    }
    static void sync(ServerPlayer p) {
        var tag=Profiles.of(p.server).player(p.getUUID()).copy(); tag.putBoolean("holdAction",Battle.of(p.server).canHold(p));tag.putBoolean("dragging",Battle.of(p.server).dragging(p));
        PacketDistributor.sendToPlayer(p,new State(tag));
    }
    static void send(Op op,int page,int slot,String id){PacketDistributor.sendToServer(new Input(op,page,slot,id));}
}
