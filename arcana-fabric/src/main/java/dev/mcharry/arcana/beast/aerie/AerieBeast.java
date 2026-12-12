package dev.mcharry.arcana.beast.aerie;

import static dev.mcharry.arcana.beast.aerie.AerieBeasts.Kind.*;
import dev.mcharry.arcana.effect.SpellEffects;
import dev.mcharry.arcana.nature.FieldLessons;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.*;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.*;
import net.minecraft.world.phys.Vec3;

public final class AerieBeast extends PathfinderMob {
    public static final int PERCHED=0, FLIGHT=1, RETURN=2, EMBERS=3, CHICK=4, CHARGING=5, GUST=6, LISTEN=7, ARCHIVE=8;
    private static final EntityDataAccessor<Integer> POSE=SynchedEntityData.defineId(AerieBeast.class, EntityDataSerializers.INT);
    static final int LIFETIME=24000;
    // Archive sounds are a fictional fixed past event; never capture actual player audio.
    private static final SoundEvent[] MEMORY={SoundEvents.WOODEN_DOOR_OPEN, SoundEvents.BELL_BLOCK, SoundEvents.AMETHYST_BLOCK_CHIME};
    public final AerieBeasts.Kind kind;
    private BlockPos nest, lectern;
    private UUID patient, participant;
    private ItemStack letter = ItemStack.EMPTY;
    private InteractionHand sendingHand = InteractionHand.MAIN_HAND;
    private int clock, adultAge, answer;
    private static final Item[] REVERSE = {Items.AMETHYST_SHARD, Items.BELL, Items.OAK_DOOR};
    private boolean spent;
    AerieBeast(EntityType<? extends AerieBeast> t, Level level, AerieBeasts.Kind k) { super(t,level); kind=k; if(k==JOBBERKNOLL) setSilent(true); }
    @Override protected void defineSynchedData(SynchedEntityData.Builder b) { super.defineSynchedData(b); b.define(POSE,PERCHED); }
    public int posture(){return entityData.get(POSE);}
    private void enter(int pose){entityData.set(POSE,pose); clock=0;}
    @Override public boolean removeWhenFarAway(double d){return false;}
    @Override public LivingEntity getControllingPassenger(){return null;}
    public boolean canPossessNow(){return posture()==PERCHED && !isVehicle() && !isPassenger() && !isNoAi() && isAlive();}
    @Override public void tick(){super.tick(); if(isAlive() && !isNoAi() && level() instanceof ServerLevel w && !SpellEffects.restrained(this)) step(w);}
    @Override public boolean isPushable(){return !(getFirstPassenger() instanceof ThestralCarriage) && super.isPushable();}
    @Override public void travel(Vec3 input){
        if(getFirstPassenger() instanceof ThestralCarriage) setDeltaMovement(Vec3.ZERO);
        else super.travel(input);
    }
    @Override protected void positionRider(Entity passenger, MoveFunction move){
        if(passenger instanceof ThestralCarriage cart){
            Vec3 at=position().subtract(cart.shafts()); move.accept(cart,at.x,at.y,at.z);
        }else super.positionRider(passenger,move);
    }
    static boolean clear(ServerLevel w,Entity e,AABB box){
        return box.minY>=w.getMinY() && box.maxY<=w.getMaxY()+1 && w.getWorldBorder().isWithinBounds(box)
                && w.hasChunksAt(BlockPos.containing(box.minX,box.minY,box.minZ),BlockPos.containing(box.maxX,box.maxY,box.maxZ))
                && w.noCollision(e,box);
    }
    private Vec3 home(){return Vec3.atBottomCenterOf(nest);}
    void step(ServerLevel w){
        if(nest==null) nest=blockPosition().immutable();
        clock++;
        switch(kind){
            case THESTRAL -> thestral(w);
            case PHOENIX -> phoenix(w);
            case THUNDERBIRD -> thunderbird(w);
            case JOBBERKNOLL -> jobberknoll(w);
        }
    }
    private void land(){setNoGravity(false); setDeltaMovement(Vec3.ZERO); enter(PERCHED);}
    // Vanilla motion handles collisions. Never teleport, load destination chunks or destroy obstructions.
    private void fly(Vec3 to, double speed){
        setNoGravity(true);
        Vec3 diff=to.subtract(position()); double len=diff.length();
        Vec3 motion=len<.001?Vec3.ZERO:diff.scale(Math.min(speed,len)/len);
        ServerLevel w=(ServerLevel)level();
        if(!clear(w,this,getBoundingBox().expandTowards(motion))) motion=Vec3.ZERO;
        for(Entity passenger:getPassengers()) if(!clear(w,passenger,passenger.getBoundingBox().expandTowards(motion))) { motion=Vec3.ZERO; break; }
        setDeltaMovement(motion);
        if(motion.horizontalDistanceSqr()>.0001){float yaw=(float)Math.toDegrees(Math.atan2(-motion.x,motion.z));setYRot(yaw); setYBodyRot(yaw); setYHeadRot(yaw);}
    }
    private void thestral(ServerLevel w){
        if(clock%32==1){w.sendParticles(ParticleTypes.ASH,getX(),getY()+.14,getZ(),3,.33,.06,.35,.005);playSound(SoundEvents.HORSE_STEP,.48f,.75f);}
        if(getFirstPassenger() instanceof ThestralCarriage cart){cart.drive(w,this);nest=blockPosition().immutable();return;}
        if(posture()==FLIGHT){double angle=Math.min(clock,200)*Math.PI/100; fly(home().add(4*Math.sin(angle), 2.6*(1-Math.cos(angle))*.5,3*(1-Math.cos(angle))),.23);
            if(clock>=200 || !isVehicle()) enter(RETURN);
        }else if(posture()==RETURN){fly(home(),.18); if(position().distanceToSqr(home())<.35){land(); if(isVehicle() && onGround()) ejectPassengers();}}
    }
    private ServerPlayer participant(ServerLevel w){
        return participant!=null && w.getEntity(participant) instanceof ServerPlayer sp ? sp : null;
    }
    private void finish(ServerLevel w){
        ServerPlayer p=participant(w);
        participant=null;
        if(p!=null) FieldLessons.complete(p,kind.id);
    }
    private void sendLetter(ServerLevel w, ServerPlayer sender, InteractionHand hand, ItemStack held){
        var book=held.get(DataComponents.WRITTEN_BOOK_CONTENT);
        String name=book==null?"":book.title().raw().trim();
        for(ServerPlayer to:w.players()){
            if(to==sender || !to.isAlive() || to.isSpectator() || distanceToSqr(to)>32*32
                    || !to.getGameProfile().name().equalsIgnoreCase(name)) continue;
            // The book stays in its owner's hand until a single server-thread transfer. No escrow,
            // payout, or saved copy that could drop on death or be replayed after a chunk reload.
            participant=sender.getUUID(); patient=to.getUUID(); letter=held; sendingHand=hand;
            enter(FLIGHT); hint(sender,"dispatch"); return;
        }
        hint(sender,"address");
    }
    private void deliver(ServerLevel w){
        ServerPlayer sender=participant(w);
        var to=patient==null?null:w.getEntity(patient);
        if(sender!=null && sender.isAlive() && !sender.isSpectator() && !SpellEffects.restrained(sender)
                && !letter.isEmpty() && sender.getItemInHand(sendingHand)==letter && to instanceof ServerPlayer p && p.isAlive()
                && !p.isSpectator() && p.position().distanceToSqr(home())<=32*32 && clock<=240){
            fly(p.position().add(0,.85,0),.24);
            if(clock%4==0) w.sendParticles(ParticleTypes.FLAME,getX(),getY()+.3,getZ(),2,.12,.1,.12,.01);
            if(distanceToSqr(p)>=4 || !hasLineOfSight(p)) return;
            int slot=p.getInventory().getFreeSlot();
            if(slot>=0){
                p.getInventory().setItem(slot,letter.split(1));
                letter=ItemStack.EMPTY; patient=null; enter(RETURN);
                hint(p,"received"); hint(sender,"delivered"); return;
            }
        }
        if(sender!=null) hint(sender,"unsent");
        participant=null; letter=ItemStack.EMPTY; patient=null; enter(RETURN);
    }
    private void phoenix(ServerLevel w){
        switch(posture()){
            case EMBERS -> {if(clock%4==0)w.sendParticles(ParticleTypes.FLAME,getX(),getY()+.3,getZ(),5,.2,.16,.2,.012);if(clock>=40){enter(CHICK);setHealth(getMaxHealth());}}
            case CHICK -> {if(clock>=1200){adultAge=0;enter(PERCHED);}}
            case FLIGHT -> {if(participant!=null){deliver(w);break;}
                var target=patient==null?null:w.getEntity(patient);if(!(target instanceof ServerPlayer p)||!p.isAlive()||p.isSpectator()||distanceToSqr(p)>24*24||clock>180){patient=null;enter(RETURN);break;}
                fly(p.position().add(0,.65,0),.22);if(distanceToSqr(p)<5 && hasLineOfSight(p)){if(p.getHealth()<p.getMaxHealth()){p.heal(6);spent=true;w.sendParticles(ParticleTypes.HEART,p.getX(),p.getEyeY(),p.getZ(),5,.25,.22,.25,.01);hint(p,"tears");}patient=null;enter(RETURN);}}
            case RETURN -> {
                fly(home(),.18);
                if(position().distanceToSqr(home())<.5){land();finish(w);if(adultAge>=LIFETIME)enter(EMBERS);}
                else if(clock>=400 && adultAge<LIFETIME){
                    // A wall may have gone up behind the courier. Settle without credit rather
                    // than forcing chunks, crossing a wall, or permanently locking out the bird.
                    participant=null;land();
                }
            }
            default -> {if(++adultAge>=LIFETIME)enter(RETURN);}
        }
    }
    private void thunderbird(ServerLevel w){
        if(posture()==PERCHED){if(clock%10==0) for(ServerPlayer p:w.players()) if(!p.isSpectator() && !SpellEffects.restrained(p) && p.isUsingItem() && p.getUseItem().is(Items.SPYGLASS) && distanceToSqr(p)<32*32 && p.hasLineOfSight(this) && p.getLookAngle().dot(getEyePosition().subtract(p.getEyePosition()).normalize())>.96){participant=p.getUUID();enter(FLIGHT);hint(p,"storm");break;}return;}
        if(posture()==RETURN){fly(home(),.24);if(position().distanceToSqr(home())<.5)land();return;}
        if(posture()==FLIGHT){double a=clock*.045; fly(home().add(4*Math.sin(a),Math.min(5,clock*.12),4*Math.cos(a)),.29); if(clock>=120)enter(CHARGING);return;}
        if(posture()==CHARGING){fly(position(),0);if(clock%5==0)w.sendParticles(ParticleTypes.ELECTRIC_SPARK,getX(),getEyeY(),getZ(),5,.65,.32,.65,0);if(clock>=30){enter(GUST);playSound(SoundEvents.LIGHTNING_BOLT_THUNDER,.38f,1.45f);}return;}
        if(posture()==GUST){if(clock%4==0)w.sendParticles(ParticleTypes.CLOUD,getX(),getY(),getZ(),12,1.7,.16,1.7,.025);
            // The local updraft cushions falls under the wings, never sets weather or creates lightning.
            for(ServerPlayer p:w.players()) if(!p.isSpectator() && !p.onGround() && Math.abs(p.getX()-getX())<4 && Math.abs(p.getZ()-getZ())<4 && p.getY()<=getY()+2 && p.getY()>=getY()-8 && hasLineOfSight(p))p.fallDistance=0;
            if(clock>=40){finish(w);enter(RETURN);}}
    }
    private void closeArchive(){lectern=null;participant=null;answer=0;enter(PERCHED);}
    static InteractionResult answerAt(Player p,InteractionHand hand,BlockPos desk){
        ItemStack held=p.getItemInHand(hand);
        if(!held.is(REVERSE[0]) && !held.is(REVERSE[1]) && !held.is(REVERSE[2]))return InteractionResult.PASS;
        Level level=p.level();
        if(p.isSpectator() || !level.hasChunkAt(desk) || !level.getBlockState(desk).is(Blocks.LECTERN)) return InteractionResult.PASS;
        for(var b:level.getEntitiesOfClass(AerieBeast.class,new AABB(desk).inflate(4))){
            if(b.kind!=JOBBERKNOLL || b.posture()!=ARCHIVE || !b.isAlive())continue;
            if(!(level instanceof ServerLevel w))return InteractionResult.SUCCESS;
            if(!desk.equals(b.lectern) || !p.getUUID().equals(b.participant))continue;
            if(SpellEffects.restrained(p) || SpellEffects.restrained(b) || b.isNoAi() || !w.mayInteract(p,desk))return InteractionResult.FAIL;
            if(b.clock<36){hint(p,"wait");return InteractionResult.SUCCESS;}
            if(!held.is(REVERSE[b.answer])){b.answer=0;hint(p,"wrong");return InteractionResult.SUCCESS;}
            w.playSound(null,desk,MEMORY[2-b.answer],SoundSource.BLOCKS,.7f,1);
            if(++b.answer==REVERSE.length){b.finish(w);b.closeArchive();hint(p,"solved");}
            else hint(p,"next");
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }
    private void jobberknoll(ServerLevel w){
        if(posture()==ARCHIVE){if(lectern==null || !w.hasChunkAt(lectern) || !w.getBlockState(lectern).is(Blocks.LECTERN) || participant(w)==null){closeArchive();return;}
            if(clock==1||clock==13||clock==25){int index=MEMORY.length-1-(clock-1)/12;w.playSound(null,lectern,MEMORY[index],SoundSource.BLOCKS,.65f,1);w.sendParticles(ParticleTypes.NOTE,lectern.getX()+.5,lectern.getY()+1.3,lectern.getZ()+.5,1,0,0,0,0);}
            if(clock==36)hint(participant(w),"puzzle");
            if(clock>=636)closeArchive();
        }else if(posture()==LISTEN){if(clock>=45)enter(PERCHED);}else if(clock%20==0){Player p=w.getNearestPlayer(this,5);if(p!=null && !p.isSpectator() && hasLineOfSight(p)){getLookControl().setLookAt(p,45,45);enter(LISTEN);}}
    }
    static void hint(Player p,String text){if(p!=null && (!(p instanceof ServerPlayer sp)||sp.connection!=null))p.sendOverlayMessage(Component.translatable("arcana.aerie."+text));}
    @Override public InteractionResult mobInteract(Player p,InteractionHand hand){
        if(!isAlive() || isNoAi() || p.isSpectator())return InteractionResult.PASS;
        if(SpellEffects.restrained(this)||SpellEffects.restrained(p)||!p.isAlive())return InteractionResult.FAIL;
        ItemStack held=p.getItemInHand(hand);
        if(!held.isEmpty() && !(switch(kind){case THESTRAL -> held.is(Items.BOOK)||held.is(Items.BEEF)||held.is(Items.COMPASS); case PHOENIX -> held.is(Items.PAPER)||held.is(Items.WRITTEN_BOOK); case THUNDERBIRD -> held.is(Items.FEATHER); case JOBBERKNOLL -> held.is(Items.BOOK)||held.is(Items.WRITTEN_BOOK);}))return super.mobInteract(p,hand);
        if(!(level() instanceof ServerLevel w))return InteractionResult.SUCCESS;
        if(nest==null)nest=blockPosition().immutable();
        switch(kind){
            case THESTRAL -> {if(held.is(Items.BOOK)){AerieBeasts.remember(p);hint(p,"remember");}
                else if(held.is(Items.COMPASS))hint(p,canPossessNow() && ThestralCarriage.hitch(w,this,p,held)?"hitched":"station");
                else if(held.is(Items.BEEF)&&AerieBeasts.canSeeThestral(p)&&getHealth()<getMaxHealth()){heal(4);held.consume(1,p);}
                else if(held.isEmpty() && posture()==PERCHED && !isVehicle() && p.startRiding(this,false,false)){enter(FLIGHT);hint(p,"ride");}else hint(p,"tracks");}
            case PHOENIX -> {if(held.is(Items.WRITTEN_BOOK)&&posture()==PERCHED&&p instanceof ServerPlayer sp)sendLetter(w,sp,hand,held);
                else if(held.is(Items.PAPER)&&!spent&&posture()==PERCHED&&p.getHealth()<p.getMaxHealth()&&p instanceof ServerPlayer){patient=p.getUUID();enter(FLIGHT);hint(p,"rescue");}else hint(p,spent?"spent":posture()==CHICK?"chick":"phoenix");}
            case THUNDERBIRD -> {if(held.is(Items.FEATHER)&&posture()==PERCHED){participant=p.getUUID();enter(FLIGHT);hint(p,"storm");}else hint(p,"look");}
            case JOBBERKNOLL -> {if(posture()!=ARCHIVE){boolean book=held.is(Items.BOOK)||held.is(Items.WRITTEN_BOOK);lectern=null;
                if(book)for(BlockPos at:BlockPos.withinManhattan(blockPosition(),3)){if(w.hasChunkAt(at)&&w.getBlockState(at).is(Blocks.LECTERN)){lectern=at.immutable();break;}}
                if(lectern!=null){participant=p.getUUID();answer=0;enter(ARCHIVE);hint(p,"archive");}else{enter(LISTEN);getLookControl().setLookAt(p,45,45);hint(p,"listen");}}}
        }return InteractionResult.SUCCESS;
    }
    @Override protected void addAdditionalSaveData(ValueOutput out){super.addAdditionalSaveData(out);out.putInt("AeriePose",posture());out.putInt("AerieClock",clock);out.putInt("AdultAge",adultAge);out.putBoolean("RescueSpent",spent);if(nest!=null)out.store("AerieNest",BlockPos.CODEC,nest);if(lectern!=null)out.store("ArchiveDesk",BlockPos.CODEC,lectern);if(patient!=null)out.store("Patient",UUIDUtil.CODEC,patient);
        if(participant!=null)out.store("AerieParticipant",UUIDUtil.CODEC,participant);
        out.putInt("ArchiveAnswer",answer);
    }
    @Override protected void readAdditionalSaveData(ValueInput in){super.readAdditionalSaveData(in);entityData.set(POSE,Mth.clamp(in.getIntOr("AeriePose",0),0,ARCHIVE));clock=in.getIntOr("AerieClock",0);adultAge=in.getIntOr("AdultAge",0);spent=in.getBooleanOr("RescueSpent",false);nest=in.read("AerieNest",BlockPos.CODEC).orElse(null);lectern=in.read("ArchiveDesk",BlockPos.CODEC).orElse(null);patient=in.read("Patient",UUIDUtil.CODEC).orElse(null);
        participant=in.read("AerieParticipant",UUIDUtil.CODEC).orElse(null);
        answer=Mth.clamp(in.getIntOr("ArchiveAnswer",0),0,REVERSE.length-1);
        if(kind==PHOENIX && posture()==FLIGHT && participant!=null){
            letter=ItemStack.EMPTY; participant=null; patient=null; enter(RETURN);
        }
    }
}
