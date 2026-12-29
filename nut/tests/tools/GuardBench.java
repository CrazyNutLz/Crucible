import java.util.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import thermos.wrapper.ChunkBlockHashMap;
import thermos.wrapper.PreviousIndex;

/** Compile beside the current map and the baseline map renamed
 * PreviousIndex in the same package. Methods measure paired lookup
 * batches (24 x 65536), not tick durations or loading operations. */
public final class GuardBench {
    static final int N=65536;
    static volatile long sink;
    int[] xs=new int[N],zs=new int[N],d=new int[N];
    ChunkBlockHashMap[] a=new ChunkBlockHashMap[128];
    PreviousIndex[] b=new PreviousIndex[128];

    GuardBench(int mode) {
        var r=new Random(49234L);
        for (int i=0;i<a.length;i++) {
            a[i]=new ChunkBlockHashMap(); b[i]=new PreviousIndex();
            for (int k=0;k<(mode==3?324:mode==2?18:9);++k) {
                int x=(mode==3?k/18:k%9/3)-10+(mode==2&&k>=9?16:0)+i;
                int z=(mode==3?k%18:k%3)-14+i;
                Chunk chunk=new EmptyChunk(null,x,z);
                a[i].put(chunk); b[i].put(chunk);
            }
        }
        for (int j=0;j<N;++j) {
            int i=d[j]=(j/512)%128;
            int span=mode==3?18:3;
            xs[j]=r.nextInt(span)-10+i+(mode==2&&r.nextBoolean()?16:0);
            zs[j]=r.nextInt(span)-14+i;
            if (mode==1&&r.nextInt(4)==0)zs[j]+=16;
        }
    }
    long query(boolean run,boolean guard) {
        long s=0;
        for (int pass=0;pass<24;pass++) {
            if (run) for(int i=0;i<N;i++) {
                ChunkBlockHashMap m=a[d[i]];int x=xs[i],z=zs[i];
                if(guard&&!m.nutHasLoaded(x,z))continue;
                Chunk c=m.get(x,z);if(c!=null)s+=c.xPosition+c.zPosition;
            }
            else for(int i=0;i<N;i++) {
                PreviousIndex m=b[d[i]];int x=xs[i],z=zs[i];
                if(guard&&!m.nutHasLoaded(x,z))continue;
                Chunk c=m.get(x,z);if(c!=null)s+=c.xPosition+c.zPosition;
            }
        }
        return s;
    }
    long present(boolean run) {
        long s=0;
        for (int pass=0;pass<24;pass++) {
            if (run) {
                for(int i=0;i<N;i++) if(a[d[i]].nutHasLoaded(xs[i],zs[i]))s+=i+1;
            } else {
                for(int i=0;i<N;i++) if(b[d[i]].nutHasLoaded(xs[i],zs[i]))s+=i+1;
            }
        }
        return s;
    }
    public static void main(String[] args) {
        boolean presence=args.length>0 && args[0].equals("presence");
        for(int t=0;t<4;++t) {
            GuardBench bench=new GuardBench(t);
            for(boolean guard:presence?new boolean[]{true}:new boolean[]{true,false})for(int n=-6;n<11;n++) {
                long prev=-1;
                for(int i=0;i<2;i++) {
                    int sw=(i+n)&1;
                    long now=System.nanoTime();long v=presence?bench.present(sw!=0):bench.query(sw!=0,guard);long time=System.nanoTime()-now;
                    if(i==1 && v!=prev)throw new AssertionError();
                    prev=sink=v;
                    if(n>=0)System.out.printf("PAIR %s%d %d %d %d 0%n",presence?"presence":guard?"guard":"get",t,n,sw,time);
                }
            }
        }
    }
}
