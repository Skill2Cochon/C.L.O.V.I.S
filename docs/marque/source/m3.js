(function(){
'use strict';
var R='#8f1d38',RD='#5a0f23',O='#e2941c',O2='#f4bd4a',N='#16291f',C='#fff6df',LID='#7c1731',PI=Math.PI,TAU=PI*2;
var sin=Math.sin,cos=Math.cos,max=Math.max,min=Math.min,abs=Math.abs,rnd=Math.random;
function cl(v,a,b){return max(a,min(b,v))}
var still=matchMedia('(prefers-reduced-motion:reduce)').matches;
var $=function(i){return document.getElementById(i)},all=function(q){return [].slice.call(document.querySelectorAll(q))};

/* le réseau */
var ND=[],LK=[],NB=54;
(function(){var g=PI*(3-Math.sqrt(5)),i,j;
 for(i=0;i<NB;i++){var y=1-2*(i+.5)/NB,r=Math.sqrt(1-y*y);ND.push([cos(g*i)*r,y,sin(g*i)*r])}
 for(i=0;i<NB;i++)for(j=i+1;j<NB;j++){var a=ND[i],b=ND[j];var dd=Math.hypot(a[0]-b[0],a[1]-b[1],a[2]-b[2]);if(dd<.56)LK.push([i,j,(i*7.13+j*3.71)%1,dd])}})();

/* nœuds en lévitation : chacun a sa propre orbite (rayon, inclinaison, vitesse, phase), jamais deux pareilles, donc un nuage et pas une forme */
function hs(i,s){var v=Math.sin(i*127.1+s*311.7)*43758.5453;return v-Math.floor(v)}
var ORB=ND.map(function(v,i){var ti=.12+hs(i,1)*.5,tz=(hs(i,2)-.5)*1.5;return {key:(i*.618034)%1,r:1.22+hs(i,3)*.3,w:(.45+hs(i,4)*.75)*(hs(i,5)>.2?1:-1),ph:hs(i,6)*TAU,si:sin(ti),co:cos(ti),sz:sin(tz),cz:cos(tz),rate:.7+hs(i,7)*1.1}});

/* ce que chaque humeur demande au visage et au corps */
var F0={smile:.55,open:0,lid:.03,brow:0,cheek:0,eye:1,lean:0,lx:0,ly:0,lw:0,k:1,amp:0,pulse:0,y:0,blush:0,ask:0,happy:0,love:0,hello:0,talk:0,hear:0,orb:0,orR:1,orS:1};
function F(o){var r={};for(var k in F0)r[k]=k in o?o[k]:F0[k];return r}
var MOOD={rest:F({}),
 listen:F({smile:.35,eye:1.14,lean:-.1,hear:1,amp:.5,orb:.3,orR:.95,orS:.7}),
 think:F({smile:.12,lid:.12,lx:.75,ly:-.85,lw:.85,lean:.08,pulse:1,orb:.38,orR:1.14,orS:.4}),
 speak:F({smile:.6,talk:1,amp:.5,orb:.33,orR:1,orS:.9}),
 ask:F({smile:.4,brow:.35,eye:1.08,lean:.11,ask:1,orb:.22,orR:1.05,orS:.5}),
 happy:F({smile:1,open:.75,cheek:1,blush:.8,happy:1,amp:.6,orb:.45,orR:1.08,orS:1.6}),
 sorry:F({smile:-.75,brow:-.75,lid:.16,ly:.75,lw:.75,lean:.07,y:9,k:.95}),
 hush:F({smile:.25,lid:1,k:.62,y:34,lw:1}),
 hello:F({smile:.95,open:.45,cheek:.35,blush:.5,hello:1,orb:.3,orR:1,orS:1}),
 love:F({smile:.9,cheek:1,blush:1,love:1,lean:-.05,orb:.26,orR:.85,orS:.55}),
 laugh:F({smile:1,open:1,cheek:1,blush:.9,amp:.9,orb:.45,orR:1.08,orS:1.7}),
 grab:F({smile:.2,open:.55,eye:1.25,lid:0}),
 sleep:F({smile:.3,lid:1,y:8,lean:.1,k:.96})};

var mouse={x:0,y:0,on:false,at:-9},list=[],now=0;
function Core(cv,o){o=o||{};this.cv=cv;this.o=o;this.f=F(MOOD[o.mood||'rest']);this.mood=o.mood||'rest';this.over=null;this.ov=0;
 this.bx=0;this.by=0;this.vx=0;this.vy=0;this.sq=0;this.sv=0;this.fx=0;this.fy=0;this.ex=0;this.ey=0;this.yaw=rnd()*6;
 this.off=[];this.det=[];this.oa=[];for(var i=0;i<NB;i++){this.off.push([0,0,0,0]);this.det.push(0);this.oa.push(ORB[i].ph)}
 this.bl=0;this.bn=1+rnd()*3;this.bt=-1;this.dbl=false;this.act=5+rnd()*4;this.look=null;this.drag=null;this.hits=[];this.pet=0;this.seen=true;this.calm=0;this.t=rnd()*20;this.waves=[];list.push(this);io.observe(cv)}
var io=new IntersectionObserver(function(es){es.forEach(function(e){list.forEach(function(k){if(k.cv===e.target)k.seen=e.isIntersecting})})},{rootMargin:'80px'});
Core.prototype.flash=function(m,s){this.over=m;this.ov=s;if(still)this.frame(.016)};
Core.prototype.kick=function(x,y,p){this.waves.push({x:x,y:y,a:0,p:p});this.sv-=2.6*p};
Core.prototype.unit=function(e){var b=this.cv.getBoundingClientRect(),s=270/b.width;return [(e.clientX-b.left-b.width/2)*s,(e.clientY-b.top-b.height/2)*s-8]};

Core.prototype.think=function(dt){ /* vie intérieure : regard, clignements, petites envies */
 var i,m=this.over||this.mood,g=MOOD[m],f=this.f,e=still?1:1-Math.exp(-dt*9);
 if(this.over){this.ov-=dt;if(this.ov<=0)this.over=null}
 for(var k in f)f[k]+=(g[k]-f[k])*e;
 this.t+=dt;var tx=0,ty=0,live=!this.o.mood&&!still;
 if(live&&mouse.on){var b=this.cv.getBoundingClientRect(),dx=mouse.x-b.left-b.width/2-this.bx*b.width/270,dy=mouse.y-b.top-b.height/2,d=Math.hypot(dx,dy)||1,n=min(1,d/190);tx=dx/d*n;ty=dy/d*n}
 var idle=now-mouse.at;
 if(live&&idle>2.6){this.act-=dt;if(this.look){tx=this.look[0];ty=this.look[1];this.look[2]-=dt;if(this.look[2]<=0)this.look=null}
  if(this.act<=0&&this.mood==='rest'&&!this.over){this.act=2.6+rnd()*3.6;var r=rnd();
   if(idle>32)this.flash('sleep',6);
   else if(r<.5)this.look=[(rnd()-.5)*2,(rnd()-.5)*1.3,.9+rnd()*1.3];
   else if(r<.66){this.vy=-210;this.sv=-2}
   else if(r<.8)this.kick((rnd()-.5)*90,(rnd()-.5)*90,.6);
   else if(r<.9)this.flash('happy',1.1);else this.sv=3.2}}
 if(this.over==='sleep'&&idle<.5){this.over=null;this.vy=-190}
 tx=tx*(1-f.lw)+f.lx*f.lw;ty=ty*(1-f.lw)+f.ly*f.lw;
 var q=still?1:1-Math.exp(-dt*16),h=still?1:1-Math.exp(-dt*5.5);
 if(abs(tx-this.ex)+abs(ty-this.ey)>1.1&&this.bt<0&&rnd()<.35)this.bt=0;
 this.ex+=(tx-this.ex)*q;this.ey+=(ty-this.ey)*q;this.fx+=(tx-this.fx)*h;this.fy+=(ty-this.fy)*h;
 if(!still&&!this.o.small){if(this.bt<0){this.bn-=dt;if(this.bn<=0){this.bt=0;this.dbl=rnd()<.2;this.bn=1.8+rnd()*3.8}}
  if(this.bt>=0){this.bt+=dt;var u=this.bt/.17;this.bl=u<1?sin(u*PI):0;if(u>=1){this.bt=-1;if(this.dbl){this.dbl=false;this.bn=.09}}}}
 /* corps : ressort */
 var hx=0,hy=0,K=95,D=9.5;if(this.drag&&this.drag.on){hx=this.drag.x;hy=this.drag.y;K=260;D=20}
 var ax=(hx-this.bx)*K-this.vx*D,ay=(hy-this.by)*K-this.vy*D;this.vx+=ax*dt;this.vy+=ay*dt;this.bx+=this.vx*dt;this.by+=this.vy*dt;
 this.sv+=(-this.sq*210-this.sv*9)*dt;this.sq=cl(this.sq+this.sv*dt,-.3,.3);
 /* nœuds : ils traînent derrière, et le pointeur les attire */
 var px=1e4,py=1e4;if(live&&mouse.on){var bb=this.cv.getBoundingClientRect(),s=270/bb.width;px=(mouse.x-bb.left-bb.width/2)*s-this.bx;py=(mouse.y-bb.top-bb.height/2)*s-8-this.by}
 for(i=0;i<this.waves.length;i++)this.waves[i].a+=dt*260;this.waves=this.waves.filter(function(w){return w.a<260});
 var P=this.P;for(i=0;i<NB;i++){var o=this.off[i],fx=-o[0]*130-o[2]*9-ax*.035,fy=-o[1]*130-o[3]*9-ay*.035;
  if(P){var qx=P[i][0],qy=P[i][1],ddx=px-qx,ddy=py-qy,dd=Math.hypot(ddx,ddy);if(dd<62&&dd>1&&P[i][2]>-.35){var a=(1-dd/62)*1500/dd;fx+=ddx*a;fy+=ddy*a}
   for(var j=0;j<this.waves.length;j++){var w=this.waves[j],wx=qx-w.x,wy=qy-w.y,wd=Math.hypot(wx,wy)||1,c=1-abs(wd-w.a)/26;if(c>0){fx+=wx/wd*c*2400*w.p;fy+=wy/wd*c*2400*w.p}}}
  o[2]+=fx*dt;o[3]+=fy*dt;o[0]=cl(o[0]+o[2]*dt,-44,44);o[1]=cl(o[1]+o[3]*dt,-44,44)}
 for(i=0;i<NB;i++){var Q=ORB[i],tg=still?0:cl((f.orb-Q.key)*10,0,1);this.det[i]=still?0:this.det[i]+(tg-this.det[i])*(1-Math.exp(-dt*Q.rate));this.oa[i]+=dt*Q.w*f.orS}
 this.yaw+=dt*(.2+.85*f.pulse+.5*f.happy+.9*f.amp*f.open);
 /* parole : syllabes irrégulières */
 var sy=abs(sin(this.t*8.3))*(.5+.5*sin(this.t*2.9+1))+.3*abs(sin(this.t*13.1));this.say=f.talk*cl(sy,0,1);
 this.pet=max(0,this.pet-dt*130);
};

Core.prototype.frame=function(dt){
 this.think(dt);var cv=this.cv,w=cv.clientWidth;if(!w)return;var d=min(3,devicePixelRatio||1),px=Math.round(w*d);if(cv.width!==px||cv.height!==px){cv.width=px;cv.height=px}
 var c=cv.getContext('2d');c.setTransform(1,0,0,1,0,0);c.clearRect(0,0,px,px);
 if(this.o.small){this.icon(c,px,w);return}
 var sc=px/270;c.translate(px/2,px/2);c.scale(sc,sc);c.translate(0,8);
 var f=this.f,t=this.t,k=f.k,R0=76*k*(1+.014*sin(t*1.6)),M=still?0:1,
 /* le corps dit l'humeur : bonjour = petit saut puis balancement, content = deux bonds, demande = gonflement lent, caressé = aplati qui frémit */
 hc=(t*.8)%1,hj=hc<.35?sin(hc/.35*PI):0,hl=hc>=.35&&hc<.5?sin((hc-.35)/.15*PI):0,hs=hc<.35?0:min(1,(hc-.35)*8)*min(1,(1-hc)*8),
 gc=(t*1.05)%1,gb=gc<.6?abs(sin(gc/.6*TAU)):0,gq=gc<.6?Math.pow(1-gb,10)*min(1,gc*12):max(0,1-(gc-.6)*10),
 hop=-(hj*16*f.hello+gb*17*f.happy)*M-abs(sin(t*11))*3*f.open*f.amp,bob=sin(t*1.6)*2.6*k,
 swl=f.ask*.05*sin(t*2.1)*M,
 dy=M*(.1*hj*f.hello-.1*hl*f.hello+.08*gb*f.happy-.13*gq*f.happy)-.11*f.love+swl,dx=-dy*.8+swl,
 trem=f.love*M,X=this.bx+f.hear*this.fx*7+trem*1.5*sin(t*33)+hs*f.hello*2.5*sin(t*6)*M,Y=this.by+f.y+bob+hop;
 /* ombre */
 var lift=cl(1+(this.by+hop)/160,.35,1.25);c.beginPath();c.ellipse(this.bx,108,56*k*lift,6*lift,0,0,TAU);c.fillStyle='rgba(22,41,31,'+(.17*lift)+')';c.fill();
 c.save();c.translate(X,Y);var sp=Math.hypot(this.vx,this.vy),va=Math.atan2(this.vy,this.vx),st=cl(sp/2600,0,.2);c.rotate(va);c.scale(1+st,1-st);c.rotate(-va);
 var jig=f.open*f.amp*sin(t*22)*.03;c.rotate(f.lean+this.fx*.04+cl(this.vx/1800,-.25,.25)+jig+f.ask*.07+hs*f.hello*.13*sin(t*6)*M+trem*.012*sin(t*30));c.translate(0,R0);c.scale((1+dx)*(1-this.sq*.6),(1+dy)*(1+this.sq));c.translate(0,-R0);
 /* position des nœuds */
 var ex=this.fx*.9+.55,ey=this.fy*.9-.1,em=Math.hypot(ex,ey)||1;ex/=em;ey/=em;
 var pit=.26-this.fy*.42,yw=this.yaw+this.fx*.75,cy=cos(yw),sy=sin(yw),cx=cos(pit),sx=sin(pit),me=this,
 P=this.P=ND.map(function(v,i){var x=v[0]*cy+v[2]*sy,z=-v[0]*sy+v[2]*cy,y=v[1]*cx-z*sx;z=v[1]*sx+z*cx;
  var r=R0*(1.075+.03*sin(t*1.8+i*1.3)+me.say*.17*max(0,sin(t*9+v[1]*5+i))+f.hear*.16*max(0,x*me.fx+y*me.fy)*(.6+.4*sin(t*7+i))+f.amp*.03*sin(t*6+i*2)),o=me.off[i];
  var q=[x*r+o[0],y*r+o[1],z,1],d=me.det[i];
  if(d>.002){var m=d*d*(3-2*d),Q=ORB[i],a=me.oa[i],ca=cos(a),sa=sin(a),
   rad=min(Q.r*f.orR,1.5)*(1+me.say*.25*(.7+.3*sin(i*1.9))+f.happy*M*.1*gb+f.hear*.05*sin(t*3+i))*R0,
   ux=ca,uy=-sa*Q.si,oz=sa*Q.co,
   ox=(ux*Q.cz-uy*Q.sz)*rad+sin(t*.9+Q.ph)*3.5+f.hear*ex*R0*.34*(.55+.45*sa)+sin(t*33+i)*1.2*f.love*M,
   oy=(ux*Q.sz+uy*Q.cz)*rad+cos(t*.7+Q.ph*1.3)*3.5+f.hear*ey*R0*.34*(.55+.45*sa)-f.happy*M*(5+6*gb);
   q[0]=q[0]*(1-m)+ox*m;q[1]=q[1]*(1-m)+oy*m;q[2]=q[2]*(1-m)+oz*m}
  return q});
 var FX=this.fx*24*k,FY=(this.fy*18-2)*k;
 function mask(x,y){return min(1,Math.pow(Math.hypot((x-FX)/(44*k),(y-FY)/(30*k)),2))}
 function net(front){
  LK.forEach(function(l){var a=P[l[0]],b=P[l[1]],z=(a[2]+b[2])/2;if((z>0)!==front)return;var loose=min(a[3],b[3]);if(loose<.03)return;
   var rt=Math.hypot(a[0]-b[0],a[1]-b[1],(a[2]-b[2])*R0)/(l[3]*R0*1.075);if(rt>2.3)return;if(rt>1.15){var fd=cl((2.3-rt)/1.15,0,1);loose*=fd*fd}if(loose<.03)return;
   var mx=(a[0]+b[0])/2,my=(a[1]+b[1])/2,m=front?mask(mx,my):1,hot=f.pulse*max(0,1-abs(((t*.85+l[2])%1)-.5)*8)+f.hear*max(0,1-abs(((t*1.6+l[2])%1)-.5)*10)*.6+M*(f.ask*max(0,1-abs(((t*.45+l[2])%1)-.5)*8)*.55+f.happy*max(0,1-abs(((t*2.2+l[2])%1)-.5)*8)*.5+f.love*max(0,1-abs(((t*3+l[2])%1)-.5)*8)*.3);
   c.globalAlpha=cl(((front?.35+.6*z:.5)*m*(1-.6*(1-k)/.38)+hot*m)*loose,0,1);c.beginPath();c.moveTo(a[0],a[1]);c.lineTo(b[0],b[1]);c.lineCap='round';c.lineWidth=((front?2.2:1.6)+hot*2)*k;c.strokeStyle=hot>.35?C:front?O2:O;c.stroke()});
  P.forEach(function(v,i){if((v[2]>0)!==front)return;c.globalAlpha=front?mask(v[0],v[1]):.8;c.beginPath();c.arc(v[0],v[1],(front?2.5+1.9*v[2]:2.4)*k,0,TAU);c.fillStyle=front?O2:O;c.fill()});c.globalAlpha=1}
 net(false);
 /* la boule */
 c.beginPath();for(var i=0;i<=72;i++){var a=i/72*TAU,w2=R0*(1+.01*sin(3*a+t*1.3)+this.say*.035*sin(6*a+t*8)+f.amp*f.open*.012*sin(5*a+t*14)+M*(f.ask*.014*sin(4*a+t*3)+f.hello*.016*sin(5*a+t*7)+f.happy*.014*sin(4*a+t*10)+f.love*.02*sin(7*a+t*12)));c[i?'lineTo':'moveTo'](cos(a)*w2,sin(a)*w2)}c.closePath();
 var lx=-R0*.34+this.fx*8,ly=-R0*.42+this.fy*6,g=c.createRadialGradient(lx,ly,R0*.06,0,0,R0*1.08);g.addColorStop(0,'#d9587d');g.addColorStop(.34,'#a8294a');g.addColorStop(1,RD);c.fillStyle=g;c.fill();
 net(true);
 this.face(c,FX,FY,k,f);c.restore()};

Core.prototype.face=function(c,FX,FY,k,f){ /* deux ovales, rien d'autre */
 var me=this,up=max(this.bl,f.lid>.5?f.lid:0),e=f.eye;c.lineCap='round';
 [-1,1].forEach(function(s){
  var far=max(0,s*me.fx),x=FX+(s*(21-2.5*far)+me.ex*5)*k,y=FY+me.ey*4*k,rx=9.5*k*e*(1-.24*far),ry=14*k*e;
  if(f.lid>.86||f.cheek>.72){var d=f.lid>.86?1:-1;c.beginPath();c.moveTo(x-11*k,y+(d>0?-2:5)*k);c.quadraticCurveTo(x,y+(d>0?11:-12)*k,x+11*k,y+(d>0?-2:5)*k);c.lineWidth=5*k;c.strokeStyle=C;c.stroke();return}
  ry*=max(.09,1-up)*(1-f.lid*.9)*(1-.28*abs(min(0,f.smile)))*(1+me.say*.1);if(f.brow>0)ry*=1+(s>0?.2:-.16)*f.brow*2;
  c.save();c.translate(x,y);c.rotate(f.brow<0?s*f.brow*-.42:0);c.beginPath();c.ellipse(0,0,rx,ry,0,0,TAU);c.fillStyle=C;c.fill();c.restore()})
};

/* petites tailles : moins de traits, yeux plus grands */
Core.prototype.icon=function(c,px,w){var s=px/100;c.scale(s,s);c.translate(50,50);var big=w>=90,mid=w>=40,r=big?35:mid?36:38;
 if(big){var P=ND.map(function(v){var a=.5,x=v[0]*cos(a)+v[2]*sin(a),z=-v[0]*sin(a)+v[2]*cos(a),y=v[1]*.96-z*.26;z=v[1]*.26+z*.96;return [x*r*1.08,y*r*1.08,z]});ball();LK.forEach(function(l){var a=P[l[0]],b=P[l[1]],z=(a[2]+b[2])/2;var m=min(1,Math.pow(Math.hypot((a[0]+b[0])/50,(a[1]+b[1]-6)/38),2.4));if(z<-.05)return;c.globalAlpha=cl((.45+.5*z)*m,0,1);c.beginPath();c.moveTo(a[0],a[1]);c.lineTo(b[0],b[1]);c.lineWidth=1.3;c.strokeStyle=O2;c.stroke()});P.forEach(function(v){if(v[2]<0)return;c.globalAlpha=min(1,Math.pow(Math.hypot(v[0]/25,(v[1]-3)/19),2.4));c.beginPath();c.arc(v[0],v[1],1.5+v[2],0,TAU);c.fillStyle=O2;c.fill()});c.globalAlpha=1}
 else{var n=mid?9:7,pts=[];for(var i=0;i<n;i++){var a=i/n*TAU-PI/2;pts.push([cos(a)*(r+6),sin(a)*(r+6)])}
  ball();c.lineJoin='round';c.beginPath();pts.forEach(function(q,i){c[i?'lineTo':'moveTo'](q[0],q[1])});c.closePath();c.lineWidth=mid?4:5;c.strokeStyle=O;c.stroke();pts.forEach(function(q){c.beginPath();c.arc(q[0],q[1],mid?4.6:6,0,TAU);c.fillStyle=O;c.fill()})}
 [-1,1].forEach(function(s2){c.beginPath();c.ellipse(s2*(big?9.8:mid?12:13),-1,big?4.6:mid?6.4:7.6,big?6.8:mid?9.6:11,0,0,TAU);c.fillStyle=C;c.fill()});
 function ball(){c.beginPath();c.arc(0,0,r,0,TAU);var g=c.createRadialGradient(-r*.34,-r*.42,r*.06,0,0,r*1.08);g.addColorStop(0,'#d9587d');g.addColorStop(.34,'#a8294a');g.addColorStop(1,RD);c.fillStyle=g;c.fill()}};

/* toucher : poke, chatouilles, caresse, lancer */
function touchable(k,onDrag){var el=k.cv,last=null;
 el.addEventListener('pointerdown',function(e){var u=k.unit(e);last=u;k.drag={sx:u[0],sy:u[1],x:0,y:0,on:false,cx:e.clientX,cy:e.clientY};el.setPointerCapture(e.pointerId)});
 el.addEventListener('pointermove',function(e){var u=k.unit(e);
  if(k.drag){var dx=u[0]-k.drag.sx,dy=u[1]-k.drag.sy;if(!k.drag.on&&Math.hypot(dx,dy)>9){k.drag.on=true;k.over='grab';k.ov=99}if(k.drag.on){if(onDrag)onDrag(e,k.drag);else{k.drag.x=dx;k.drag.y=dy}}}
  else if(last&&e.pointerType==='mouse'&&Math.hypot(u[0]-k.bx,u[1]-k.by)<74&&k.mood==='rest'){k.pet+=Math.hypot(u[0]-last[0],u[1]-last[1]);if(k.pet>430&&!k.over){k.flash('love',2.4);k.pet=0}}last=u});
 function up(e){var d=k.drag;k.drag=null;if(!d)return;if(d.on){k.over='happy';k.ov=.9;return}if(e.type==='pointercancel')return;
  var u=k.unit(e);if(Math.hypot(u[0]-k.bx,u[1]-k.by)>92)return;k.kick(u[0]-k.bx,u[1]-k.by,1);k.hits=k.hits.filter(function(h){return now-h<1.7});k.hits.push(now);
  if(k.hits.length>=3){k.flash('laugh',1.8);k.vy=-160}else{k.flash('happy',.75);k.f.happy=0}}
 el.addEventListener('pointerup',up);el.addEventListener('pointercancel',up)}

/* la page */
var big=new Core($('main')),ph=new Core($('ov'));touchable(big);
all('[data-m]').forEach(function(cv){new Core(cv,{mood:cv.dataset.m})});
all('[data-i]').forEach(function(b){b.dataset.i.split(',').forEach(function(px){var s=document.createElement('span'),cv=document.createElement('canvas');cv.style.width=px+'px';cv.setAttribute('aria-hidden','true');s.appendChild(cv);b.appendChild(s);new Core(cv,{small:true,mood:'rest'})})});
if($('rb'))new Core($('rb'),{mood:'hello'});
function setS(s){big.mood=s;big.over=null;all('[data-s]').forEach(function(b){b.setAttribute('aria-pressed',String(b.dataset.s===s))});if(still)big.frame(.016)}
all('[data-s]').forEach(function(b){b.addEventListener('click',function(){setS(b.dataset.s)})});

/* scène du téléphone */
var timer=0,say=$('say'),yn=$('yn'),go=$('go');
function step(m,txt,ask){ph.mood=m;say.textContent=txt;yn.hidden=!ask;if(still)ph.frame(.016)}
function later(ms,fn){clearTimeout(timer);timer=setTimeout(fn,ms)}
function scene(){go.disabled=true;step('listen','');$('you').textContent='« Réponds que j’arrive à 19 h »';later(2300,function(){step('think','');later(1700,function(){step('ask','J’envoie « J’arrive à 19 h » à Camille ?',true);yn.querySelector('button').focus({preventScroll:true})})})}
function end(m,txt,sent){step(m,txt);if(sent){$('sent').hidden=false}later(2600,function(){step('rest','');$('you').textContent='';go.disabled=false;go.textContent='Rejouer la scène'})}
go.addEventListener('click',function(){$('sent').hidden=true;scene()});
$('yes').addEventListener('click',function(){end('happy','C’est parti !',true)});
$('no').addEventListener('click',function(){end('sorry','Très bien, je n’envoie rien.')});
touchable(ph,function(e,d){var el=ph.cv,box=$('phone');if(!d.l){d.l={x:d.cx-el.offsetLeft,y:d.cy-el.offsetTop}}el.style.right='auto';el.style.bottom='auto';el.style.left=cl(e.clientX-d.l.x,-10,box.clientWidth-el.offsetWidth+10)+'px';el.style.top=cl(e.clientY-d.l.y,40,box.clientHeight-el.offsetHeight)+'px'});

addEventListener('pointermove',function(e){mouse.x=e.clientX;mouse.y=e.clientY;mouse.on=true;mouse.at=now},{passive:true});
addEventListener('pointerdown',function(e){mouse.x=e.clientX;mouse.y=e.clientY;mouse.on=true;mouse.at=now},{passive:true});
document.addEventListener('pointerleave',function(){mouse.on=false});
var lastT=0;function loop(ms){now=ms/1000;var dt=cl(now-lastT,.001,.034);lastT=now;list.forEach(function(k){if(k.seen)k.frame(dt)});if(!still)requestAnimationFrame(loop)}
requestAnimationFrame(loop);if(still)addEventListener('resize',function(){requestAnimationFrame(loop)});
if(!still){big.by=-190;setTimeout(function(){big.flash('hello',2.6)},700)}
window.__clovis={setS:setS,big:big};
})();
