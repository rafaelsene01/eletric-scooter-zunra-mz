import cairosvg, sys
W='#FFFFFFFF'; Y='#FFFFC83D'; ACC='#FF2DD4BF'
def circ(cx,cy,r): return f"M{cx-r},{cy}a{r},{r} 0 1,0 {2*r},0a{r},{r} 0 1,0 {-2*r},0z"
# (pathData, fill, stroke, strokeWidth)
FG = [
  # rastro de velocidade
  ("M18,50 L27,50", None, ACC, 2.6),
  ("M15,56 L25,56", None, ACC, 2.6),
  ("M19,62 L26,62", None, ACC, 2.6),
  # pneus
  (circ(37,67,9.5), None, W, 4.2),
  (circ(73,67,9.5), None, W, 4.2),
  # cubos
  (circ(37,67,2.6), W, None, 0),
  (circ(73,67,2.6), W, None, 0),
  # balança traseira
  ("M37,67 L50,59", None, W, 4.2),
  # garfo dianteiro
  ("M66,42 L73,67", None, W, 4.2),
  # guidão
  ("M66,42 L64,36 M60,35 L68,37", None, W, 3.4),
  # carenagem/corpo (assento + tanque + barriga)
  ("M28,49 C30,46 40,46 47,46.5 L52,42 C56,40 62,40 66.5,42.5 L68,46 C65,49 62,53 59,57 L50,61 C46,62 43,60 41,57 L33,54 C30,53 28,51 28,49 Z", W, None, 0),
  # banco (detalhe escuro)
  ("M30,48.6 C33,47.6 40,47.6 46,48 L44.5,50 C39,50 34,50.2 30.5,50.6 Z", '#FF0B1F3A', None, 0),
  # lanterna traseira
  (circ(29.2,49.6,1.5), '#FFFF4D5E', None, 0),
  # farol
  (circ(68.8,45.2,1.8), Y, None, 0),
  # raio (elétrica)
  ("M56,43.5 L50.5,51.5 L54.2,51.5 L51.8,58 L58.8,49 L55,49 L57.8,43.5 Z", Y, None, 0),
]
SCALE=0.8; TX=4.2; TY=-1.8
BG_STOPS=[(0,'#FF0F766E'),(1,'#FF0B1F3A')]

def svg_color(c): return '#'+c[3:] if c and len(c)==9 else c
def to_svg(mask=True, size=432):
    p=[]
    for d,f,s,w in FG:
        a=f'd="{d}" fill="{svg_color(f) if f else "none"}"'
        if s: a+=f' stroke="{svg_color(s)}" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round"'
        p.append(f'<path {a}/>')
    clip='<clipPath id="m"><circle cx="54" cy="54" r="36"/></clipPath>' if mask else ''
    cl='clip-path="url(#m)"' if mask else ''
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 108 108"><defs>{clip}
<linearGradient id="g" x1="0" y1="0" x2="108" y2="108" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="{svg_color(BG_STOPS[0][1])}"/><stop offset="1" stop-color="{svg_color(BG_STOPS[1][1])}"/></linearGradient></defs>
<g {cl}><rect width="108" height="108" fill="url(#g)"/><g transform="translate({TX},{TY}) translate(54,54) scale({SCALE}) translate(-54,-54)">{''.join(p)}</g></g>
{'' if mask else '<circle cx="54" cy="54" r="33" fill="none" stroke="red" stroke-width="0.3"/>'}</svg>'''

def to_vd():
    out=['<?xml version="1.0" encoding="utf-8"?>','<!-- Funride v2: moto elétrica com raio (gerado por icon/gen.py) -->',
         '<vector xmlns:android="http://schemas.android.com/apk/res/android"','    android:width="108dp"','    android:height="108dp"','    android:viewportWidth="108"','    android:viewportHeight="108">',
         f'    <group android:pivotX="54" android:pivotY="54" android:scaleX="{SCALE}" android:scaleY="{SCALE}" android:translateX="{TX}" android:translateY="{TY}">']
    for d,f,s,w in FG:
        out.append('    <path')
        out.append(f'        android:pathData="{d}"')
        out.append(f'        android:fillColor="{f if f else "#00000000"}"')
        if s:
            out+= [f'        android:strokeColor="{s}"', f'        android:strokeWidth="{w}"','        android:strokeLineCap="round"','        android:strokeLineJoin="round"']
        out[-1]+=' />'
    out.append('    </group>')
    out.append('</vector>')
    return '\n'.join(out)+'\n'

def bg_vd():
    items='\n'.join(f'                <item android:offset="{o}" android:color="{c}" />' for o,c in BG_STOPS)
    return f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="0"
                android:startY="0"
                android:endX="108"
                android:endY="108">
{items}
            </gradient>
        </aapt:attr>
    </path>
</vector>
'''
cairosvg.svg2png(bytestring=to_svg(True).encode(), write_to='./preview_round.png')
cairosvg.svg2png(bytestring=to_svg(False).encode(), write_to='./preview_full.png')
cairosvg.svg2png(bytestring=to_svg(True,48).encode(), write_to='./preview_48.png')
open('./ic_launcher_foreground.xml','w').write(to_vd())
open('./ic_launcher_background.xml','w').write(bg_vd())

# ---- ícone de notificação: silhueta branca (sem rastro, sem cores) ----
STAT_SCALE=1.55; STAT_TX=-1.5; STAT_TY=-2.5
def stat_shapes():
    out=[]
    for d,f,s,w in FG:
        if s==ACC: continue                      # sem rastro
        if f in (Y,'#FF0B1F3A','#FFFF4D5E'): continue  # detalhes coloridos somem
        out.append((d, W if f else None, W if s else None, w))
    return out
def stat_vd():
    o=['<?xml version="1.0" encoding="utf-8"?>','<!-- Ícone pequeno da notificação (silhueta branca da moto) -->',
       '<vector xmlns:android="http://schemas.android.com/apk/res/android"','    android:width="24dp"','    android:height="24dp"',
       '    android:viewportWidth="108"','    android:viewportHeight="108">',
       f'    <group android:pivotX="54" android:pivotY="54" android:scaleX="{STAT_SCALE}" android:scaleY="{STAT_SCALE}" android:translateX="{STAT_TX}" android:translateY="{STAT_TY}">']
    for d,f,s,w in stat_shapes():
        o.append('    <path'); o.append(f'        android:pathData="{d}"'); o.append(f'        android:fillColor="{f or "#00000000"}"')
        if s: o+=[f'        android:strokeColor="{s}"',f'        android:strokeWidth="{w}"','        android:strokeLineCap="round"','        android:strokeLineJoin="round"']
        o[-1]+=' />'
    o+=['    </group>','</vector>']; return '\n'.join(o)+'\n'
def stat_svg(size):
    p=''.join(f'<path d="{d}" fill="{"#fff" if f else "none"}" '+(f'stroke="#fff" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round"' if s else '')+'/>' for d,f,s,w in stat_shapes())
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 108 108"><rect width="108" height="108" fill="#333"/><g transform="translate({STAT_TX},{STAT_TY}) translate(54,54) scale({STAT_SCALE}) translate(-54,-54)">{p}</g></svg>'
cairosvg.svg2png(bytestring=stat_svg(96).encode(), write_to='./stat_96.png')
cairosvg.svg2png(bytestring=stat_svg(24).encode(), write_to='./stat_24.png')
open('./ic_stat_moto.xml','w').write(stat_vd())
