package dev.mcharry.arcana;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

final class Visuals {
    enum Shape { BOLT, BIND, SPARK, CHANT }
    record Beam(Vec3 start,Vec3 end,int color,Shape shape) implements CustomPacketPayload {
        static final Type<Beam> ID=new Type<>(Arcana.id("beam"));
        static final StreamCodec<RegistryFriendlyByteBuf,Beam> CODEC=StreamCodec.of((b,p)->{b.writeVec3(p.start);b.writeVec3(p.end);b.writeInt(p.color);b.writeEnum(p.shape);},b->new Beam(b.readVec3(),b.readVec3(),b.readInt(),b.readEnum(Shape.class)));
        public Type<Beam> type(){return ID;}
    }
    static void send(ServerLevel world,Vec3 from,Vec3 to,int color,Shape shape){
        Vec3 mid=from.lerp(to,.5); PacketDistributor.sendToPlayersNear(world,null,mid.x,mid.y,mid.z,96,new Beam(from,to,color,shape));
    }
    static Vec3 muzzle(LivingEntity p){var f=p.getLookAngle();return p.getEyePosition().add(f.scale(.42)).add(-f.z*.23,-.24,f.x*.23);}
    static void sound(LivingEntity p,String id){var l=(ServerLevel)p.level();l.playSound(null,p.getX(),p.getY(),p.getZ(),BuiltInRegistries.SOUND_EVENT.get(Arcana.id("spell."+id)),SoundSource.PLAYERS,.75f,1f);}
}
