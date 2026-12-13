// Draws the dartboard launcher icons as PNGs (no image libraries needed).
const zlib=require('zlib'),fs=require('fs');
function png(size,file,boardFrac,bg){const w=size,h=size,raw=Buffer.alloc((w*4+1)*h),c=size/2;
 const rings=[[0.50,[14,17,22]],[0.40,[229,57,53]],[0.30,[244,236,216]],[0.19,[47,191,113]],[0.08,[229,57,53]]];
 for(let y=0;y<h;y++){raw[y*(w*4+1)]=0;for(let x=0;x<w;x++){const d=Math.hypot(x+.5-c,y+.5-c)/(size*boardFrac);let col=bg,a=bg?255:0;
   for(const[r,cc]of rings)if(d<=r){col=cc;a=255}const o=y*(w*4+1)+1+x*4;raw[o]=col?col[0]:0;raw[o+1]=col?col[1]:0;raw[o+2]=col?col[2]:0;raw[o+3]=a}}
 const t=[];for(let n=0;n<256;n++){let k=n;for(let j=0;j<8;j++)k=k&1?0xedb88320^(k>>>1):k>>>1;t[n]=k>>>0}
 const crc=b=>{let r=0xffffffff;for(const x of b)r=t[(r^x)&255]^(r>>>8);return(r^0xffffffff)>>>0};
 const chunk=(ty,data)=>{const l=Buffer.alloc(4);l.writeUInt32BE(data.length);const td=Buffer.concat([Buffer.from(ty),data]);const cr=Buffer.alloc(4);cr.writeUInt32BE(crc(td));return Buffer.concat([l,td,cr])};
 const ih=Buffer.alloc(13);ih.writeUInt32BE(w,0);ih.writeUInt32BE(h,4);ih[8]=8;ih[9]=6;
 fs.writeFileSync(file,Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',ih),chunk('IDAT',zlib.deflateSync(raw)),chunk('IEND',Buffer.alloc(0))]))}
const dir=process.argv[2];
png(432,dir+'/mipmap-xxxhdpi/ic_launcher_fg.png',0.62,null); // adaptive foreground: board inside the safe zone
png(192,dir+'/mipmap-xxxhdpi/ic_launcher.png',1,[14,17,22]); // older Android
