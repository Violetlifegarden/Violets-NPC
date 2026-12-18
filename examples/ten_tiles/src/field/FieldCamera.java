package field;

import com.huashanlunjian.glbrender.GlbRenderContent;
import com.huashanlunjian.glbrender.npc.GlbNpc;
import com.huashanlunjian.glbrender.npc.data.NpcScriptData;
import com.huashanlunjian.glbrender.npc.script.GlbNpcScripts;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import static net.minecraft.world.level.block.Blocks.*;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.lwjgl.opengl.GL11;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Only sets the location, observes the trial, and encodes Minecraft's render target. No action or shot logic. */
@Mod("furrow")
public class FieldCamera {
    final Path out=Path.of(System.getProperty("furrow.take")).toAbsolutePath().normalize();
    final long start=System.nanoTime();
    volatile boolean ready, stop, closed;
    volatile int tick=-1;
    int warmup, count, end=-1, frame;
    GlbNpc npc;
    Set set;
    PrintWriter ledger, frames;
    Process encoder;
    OutputStream stream;
    ByteBuffer pixels;
    byte[] rgba;
    long begin;
    boolean bound;
    public FieldCamera() {
        if (!out.equals(Path.of("").toAbsolutePath().normalize()) || !out.getParent().endsWith("takes")) throw new IllegalStateException("Expected isolated take folder");
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
        NeoForge.EVENT_BUS.addListener(this::record);
    }
    void client(ClientTickEvent.Post event) {
        var mc=Minecraft.getInstance(); mc.options.hideGui=true; mc.options.pauseOnLostFocus=false;
        if(mc.level!=null && mc.player!=null && mc.screen==null && mc.getOverlay()==null && ++warmup>35) ready=true;
        if(System.nanoTime()-start > 200_000_000_000L) stop=true;
        if(stop) finish();
    }
    void setup(ServerPlayer p) throws IOException {
        if(!p.getServer().isSingleplayer() || !p.getServer().getWorldData().getLevelName().equals("glbrender-test")) throw new IllegalStateException("Not the new test world");
        var world=p.serverLevel();
        var o=new BlockPos(p.getBlockX()-8,185,p.getBlockZ());
        p.setGameMode(GameType.SPECTATOR); p.teleportTo(world,o.getX()+8,191,o.getZ()+6,180,26);
        world.setWeatherParameters(18000,0,false,false); world.setDayTime(1150);
        set=new Set(world,o); set.build();
        npc=GlbRenderContent.INSTANCE.getGLB_NPC().get().create(world);
        npc.setModelId(System.getProperty("furrow.model")); npc.setPersistenceRequired();
        npc.getConfig().setWander(false); npc.getConfig().setLookPlayer(false);
        npc.getData().setScript(new NpcScriptData("",false,"hazel","dawn.js","farm"));
        npc.moveTo(o.getX()+.5,185,o.getZ()+3.5,0,0);
        npc.setYBodyRot(0); npc.setYHeadRot(0);
        if(!world.addFreshEntity(npc) || !npc.getStorage().isEmpty() || !npc.getMainHandItem().isEmpty()) throw new IllegalStateException("Spawn check failed");
        ledger=new PrintWriter(Files.newBufferedWriter(out.resolve("world.csv")),true);
        ledger.println("tick,shot,x,y,z,yaw,hand,damage,oak,planks,sticks,bench,hoes,logsLeft,placed,grass,farmland,mask");
        System.out.println("FURROW ready at "+o+" npc="+npc.getStringUUID());
    }
    boolean is(int x,int y,int z,Block b){return set.w.getBlockState(set.at(x,y,z)).is(b);}
    void server(ServerTickEvent.Post event) {
        if(!ready || stop || closed) return;
        try {
            if(npc==null) {
                var players=event.getServer().getPlayerList().getPlayers(); if(players.size()!=1) return;
                setup(players.getFirst()); return;
            }
            if(Files.exists(out.resolve("abort"))) { stop=true; return; }
            if (npc.getActivePythonScriptId()!=null) bound=true;
            if (!bound) return;
            int t=count++;
            var sections=GlbNpcScripts.INSTANCE.snapshot(npc).getWorld();
            if(sections.size()!=1 || sections.getFirst().getErrored()) throw new IllegalStateException("Storyboard missing or stopped");
            var lines=sections.getFirst().getLines();
            String shot=lines.isEmpty()?"warm":lines.getLast().replace("SHOT:","").trim();
            int grass=0,land=0,mask=0;
            for(int z=1;z<=2;z++) for(int x=10;x<=14;x++) {
                if(is(x,-1,z,GRASS_BLOCK))grass++;
                if(is(x,-1,z,FARMLAND)){land++;mask|=1<<(5*(z-1)+x-10);}
            }
            var hand=npc.getMainHandItem(); var inv=npc.getStorage();
            int logs=(is(2,0,1,OAK_LOG)?1:0)+(is(2,1,1,OAK_LOG)?1:0);
            boolean table=is(7,0,1,CRAFTING_TABLE);
            if(t==0 && (grass!=10 || logs!=2 || table)) throw new IllegalStateException("Invalid initial plot");
            ledger.printf(Locale.ROOT,"%d,%s,%.3f,%.3f,%.3f,%.2f,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                t,shot,npc.getX()-set.o.getX(),npc.getY()-set.o.getY(),npc.getZ()-set.o.getZ(),npc.getYRot(),
                BuiltInRegistries.ITEM.getKey(hand.getItem()).getPath(),hand.getDamageValue(),inv.countItem(Items.OAK_LOG),
                inv.countItem(Items.OAK_PLANKS),inv.countItem(Items.STICK),inv.countItem(Items.CRAFTING_TABLE),inv.countItem(Items.WOODEN_HOE),
                logs,table?1:0,grass,land,mask);
            if(t>65)tick=t;
            if (npc.getActivePythonScriptId()==null && end<0) end=t;
            if (end>=0 && t-end>=8) {
                ledger.close();
                if (mask!=1023 || !table || logs!=0 || !hand.is(Items.WOODEN_HOE) || hand.getDamageValue()!=10 || !shot.equals("finish"))
                    throw new IllegalStateException("Unverified final world: "+mask+" damage="+hand.getDamageValue()+" shot="+shot);
                String summary="actor="+npc.getStringUUID()+" model="+npc.getModelId()+" origin="+set.o+" ticks="+t+" logsRemoved=2 tablePlaced=true woodenHoeDamage=10 grass=0 farmland=10 mask=1023";
                Files.writeString(out.resolve("verified.txt"),summary+"\n"); System.out.println("FURROW "+summary); stop=true;
            }
        } catch(Throwable ex) { ex.printStackTrace(); stop=true; }
    }
    void record(RenderFrameEvent.Post event) {
        int t=tick; if(t<0 || closed || stop)return;
        var target=Minecraft.getInstance().getMainRenderTarget();
        int w=target.width,h=target.height;
        try {
            if(encoder==null) {
                encoder=new ProcessBuilder("ffmpeg.exe","-nostdin","-v","error","-f","rawvideo","-pix_fmt","rgba","-s",w+"x"+h,"-r","30","-i","pipe:0","-vf","vflip","-an","-c:v","libx264","-preset","veryfast","-crf","12","-pix_fmt","yuv420p","-movflags","+faststart","rush.mp4").redirectError(out.resolve("encoder.log").toFile()).start();
                stream=encoder.getOutputStream(); frames=new PrintWriter(Files.newBufferedWriter(out.resolve("frames.csv")));
                frames.println("frame,tick,ns"); pixels=ByteBuffer.allocateDirect(w*h*4); rgba=new byte[w*h*4];
                begin=System.nanoTime(); System.out.println("FURROW camera "+w+"x"+h);
            }
            long ns=System.nanoTime()-begin;
            if(ns*30/1_000_000_000L < frame) return;
            if(w*h*4!=rgba.length) throw new IllegalStateException("Window resized");
            int old=GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            try {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D,target.getColorTextureId()); pixels.clear();
                GL11.glGetTexImage(GL11.GL_TEXTURE_2D,0,GL11.GL_RGBA,GL11.GL_UNSIGNED_BYTE,pixels);
                pixels.get(rgba);
            } finally { GL11.glBindTexture(GL11.GL_TEXTURE_2D,old); }
            stream.write(rgba);frames.println(frame+","+t+","+ns);frame++;
        } catch(Exception ex) { ex.printStackTrace();stop=true; }
    }
    void finish() {
        if(closed)return; closed=true;
        try {
            if(frames!=null) frames.close();
            if(stream!=null) stream.close();
            if(encoder!=null && encoder.waitFor(15,TimeUnit.SECONDS) && encoder.exitValue()==0 && frame>0)
                Files.writeString(out.resolve("encoded.txt"),frame+" frames\n");
        } catch(Exception ex) { ex.printStackTrace(); }
        Minecraft.getInstance().stop();
    }
}
