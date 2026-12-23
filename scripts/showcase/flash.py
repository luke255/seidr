import subprocess,sys
W,H=54,80
lin=[(i/255/12.92 if i/255<=.04045 else ((i/255+.055)/1.055)**2.4) for i in range(256)]
for f in sys.argv[1:]:
    raw=subprocess.run(["ffmpeg","-v","error","-stream_loop","1","-i",f,"-vf",f"fps=60,scale={W}:{H}:flags=area,format=rgb24","-f","rawvideo","-"],capture_output=True).stdout
    n=len(raw)//(W*H*3); P=W*H; hits=[[] for _ in range(n)]
    for p in range(P):
        ys=[.2126*lin[raw[k*P*3+p*3]]+.7152*lin[raw[k*P*3+p*3+1]]+.0722*lin[raw[k*P*3+p*3+2]] for k in range(n)]
        lo=hi=ys[0]; d=0; ev=[]
        for k,v in enumerate(ys):
            if d>=0:
                hi=max(hi,v)
                if hi-v>=.1 and v<.8: ev.append(k); d=-1; lo=v; continue
            if d<=0:
                lo=min(lo,v)
                if v-lo>=.1 and lo<.8: ev.append(k); d=1; hi=v
        # seconds in which this spot changes more than 6 times (over 3 flashes)
        for i in range(len(ev)-6):
            if ev[i+6]-ev[i]<60: hits[ev[i+6]].append(p)
    worst=max(len(set(sum(hits[k:k+10],[])))/P for k in range(0,n,5))
    print(f,"largest area flashing over 3 times a second: %.1f%% of the picture (WCAG limit is 25%% of any 10 degree view)"%(worst*100))
