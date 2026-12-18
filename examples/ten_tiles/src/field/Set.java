package field;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import static net.minecraft.world.level.block.Blocks.*;
import java.util.Random;

/** Morning orchard location. Everything is constructed BEFORE the empty-handed actor enters. */
final class Set {
    final ServerLevel w;
    final BlockPos o;
    final Random rng = new Random(3498);
    Set(ServerLevel w, BlockPos origin) { this.w=w; o=origin; }
    BlockPos at(int x,int y,int z) { return o.offset(x,y,z); }
    void put(int x,int y,int z,Block b) {
        var state=b.defaultBlockState();
        if (b instanceof LeavesBlock) state=state.setValue(LeavesBlock.PERSISTENT,true);
        w.setBlock(at(x,y,z),state,2);
    }
    void tree(int x,int z,int h,boolean pink) {
        for (int y=0;y<h;y++) put(x,y,z,pink?CHERRY_LOG:BIRCH_LOG);
        for(int y=h-2;y<=h+2;y++) for(int i=-3;i<=3;i++) for(int j=-3;j<=3;j++) {
            int r= i*i+j*j+(y-h)*(y-h)*2;
            if (r<=8+rng.nextInt(5) && (i!=0||j!=0||y>=h)) put(x+i,y,z+j,pink?CHERRY_LEAVES:OAK_LEAVES);
        }
    }
    void cottage(int cx,int z) {
        for(int i=-4;i<=4;i++) for(int j=-6;j<=0;j++) {
            int peak=5+(4-Math.abs(i));
            if (j==0||j==-6||Math.abs(i)==4) for(int y=0;y<peak;y++) {
                Block b=y==0?STONE_BRICKS:y==4||i%4==0?STRIPPED_SPRUCE_LOG:SMOOTH_SANDSTONE;
                if (j==0 && Math.abs(i)==2 && (y==1||y==2)) b=CYAN_STAINED_GLASS;
                if (j==0 && i==0 && y<3) b=DARK_OAK_PLANKS;
                put(cx+i,y,z+j,b);
            }
        }
        for(int x=-5;x<=5;x++) for(int j=-7;j<=1;j++) {
            int y=9-Math.abs(x);
            put(cx+x,y,z+j,j==1?DARK_OAK_PLANKS:RED_TERRACOTTA);
            put(cx+x,y-1,z+j,j==1?SPRUCE_PLANKS:BRICKS);
        }
        for(int y=5;y<=9;y++) put(cx+3,y,z-4,BRICKS);
        put(cx+3,10,z-4,CAMPFIRE);
        for (int side:new int[]{-1,1}) {
            put(cx+side*2,0,z+1,GRASS_BLOCK);
            put(cx+side*2,1,z+1,POPPY);
            put(cx+side,0,z+1,BARREL); put(cx+side,1,z+1,LANTERN);
        }
    }
    void fence(int start,int end,int z) {
        for (int x=start;x<=end;x++) {
            w.setBlock(at(x,0,z),OAK_FENCE.defaultBlockState()
                .setValue(BlockStateProperties.EAST,x<end).setValue(BlockStateProperties.WEST,x>start),2);
            if ((x-start)%6==0) { put(x,0,z,SPRUCE_LOG); put(x,1,z,LANTERN); }
        }
    }
    void build() {
        // Floor is Y-1. Natural light, full blocks on all pedestrian marks, no pre-tilled cells.
        for (int x=-25;x<=39;x++) for (int z=-26;z<=26;z++) {
            put(x,-2,z,DIRT); put(x,-1,z,GRASS_BLOCK);
            if ((x< -3 || x>18 || z< -4 || z>6) && rng.nextInt(5)==0) {
                Block[] plants={SHORT_GRASS,SHORT_GRASS,OXEYE_DAISY,DANDELION,CORNFLOWER,POPPY};
                put(x,0,z,plants[rng.nextInt(plants.length)]);
            }
        }
        cottage(4,-9);
        for(int x=-22;x<38;x+=5) {
            tree(x,-18-rng.nextInt(5),4+rng.nextInt(4),x%3==0);
            tree(x,13+rng.nextInt(6),4+rng.nextInt(4),x%2==0);
        }
        for(int x:new int[]{-9,24}) for(int z=-12;z<=11;z+=6) tree(x,z,4+rng.nextInt(3),z==0);
        tree(-4,-4,5,true); tree(13,-10,5,true); tree(20,-6,4,false); tree(21,11,5,true);
        // A leafy windbreak closes the horizon behind the workshop and the chopper.
        for (int i=-17;i<=18;i++) for (int y=0;y<3;y++) {
            put(-12,y,i,OAK_LEAVES); put(24,y,i,OAK_LEAVES);
            put(i+5,y,-16,OAK_LEAVES); put(i+5,y,14,OAK_LEAVES);
        }
        fence(-7,1,-5); fence(6,22,-5); fence(-7,22,9);
        for (int x=-4;x<=19;x++) for(int z:new int[]{-4,7}) {
            if (x==3||x==4) continue;
            if (rng.nextBoolean()) put(x,0,z,rng.nextBoolean()?OXEYE_DAISY:ORANGE_TULIP);
            else if (x%3==0) put(x,0,z,OAK_LEAVES);
        }
        for(int x=0;x<=18;x++) {
            if (x>=9 && x<=15) {
                put(x,-1,-1,WATER); put(x,-1,0,SPRUCE_PLANKS); put(x,-1,3,SPRUCE_PLANKS);
                if(x==9 || x==15) for(int z=1;z<=2;z++) put(x,-1,z,SPRUCE_PLANKS);
            } else if (x>2) put(x,-1,3,rng.nextBoolean()?COARSE_DIRT:ROOTED_DIRT);
        }
        for(int x=5;x<=8;x++) for(int z=0;z<=2;z++) put(x,-1,z,(x+z)%4==0?POLISHED_ANDESITE:STONE_BRICKS);
        for(int x=5;x<=8;x++) put(x,0,-1,x==5||x==8?BARREL:BOOKSHELF);
        put(5,1,-1,LANTERN); put(8,1,-1,FLOWER_POT);
        for(int x:new int[]{-2,17}) {
            put(x,0,0,HAY_BLOCK); put(x,0,-1,HAY_BLOCK); put(x,1,-1,HAY_BLOCK);
            put(x+1,0,-1,PUMPKIN);
        }
        // Exactly two oak logs and no table, tools, loose drops or starting materials.
        put(2,0,1,OAK_LOG); put(2,1,1,OAK_LOG);
    }
}
