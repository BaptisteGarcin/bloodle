# A random Java project of two modules, and random edits of it, for checks/incremental.py.
# A file that uses another one names it and nothing of its signature (`var`, "" + x), so that a change over there
# changes what javac writes for a file whose source stays the same.
import glob,os,random,re,shutil,subprocess

PACKAGES={'lib':['p','p.sub','q'],'app':['q','r']}
# Few names, so that new files take over names that others use, those of the JDK among them.
NAMES=['Ant','Bee','Cat','Dog','Elk','Fox','Gnu','Hen','Ibis','Jay','Kite','Lark','Mole','Newt','List','Set','Map','Objects','Thread','Record']
# Those java.lang or java.util have too: a wildcard import of one would not compile.
TAKEN={'List','Set','Map','Objects','Thread','Record'}
RETURNS={'int':'7','long':'8L','String':'"s"','Integer':'9','Object':'"o"'}
BOX='package p;\npublic class Box<T> {\n    private T held;\n    public T get() { return held; }\n}\n'

# What Lombok may be told to write for a type of each kind.
LOMBOK={'class':['Getter','Setter','ToString','EqualsAndHashCode','NoArgsConstructor','AllArgsConstructor','RequiredArgsConstructor','Data','Value','Builder','SuperBuilder','With','Accessors(fluent = true)','Accessors(chain = true)','FieldNameConstants','Getter','Setter','Getter'],
        'abstract':['Getter','Setter','ToString','EqualsAndHashCode','NoArgsConstructor','Data','SuperBuilder','Accessors(fluent = true)','FieldNameConstants','Getter'],
        'enum':['Getter','ToString'],'record':['Builder','With']}
ZERO={'int':'1','long':'1L','String':'"s"'}

class Type:
    def __init__(s,id,mod,pkg,name,kind):
        s.id,s.mod,s.pkg,s.name,s.kind=id,mod,pkg,name,kind
        s.sup=None; s.ifs=[]; s.consts={}; s.fields={}; s.methods={}; s.uses=[]; s.nested={}; s.annos=[]; s.host=None
        s.notes=set(); s.delegate=False; s.over=False; s.box=None; s.abstract=None; s.retention='CLASS'; s.values=['V0','V1']; s.generic=False; s.private=set(); s.lit=1; s.final=False; s.deprecated=False

class Project:
    def __init__(s,seed,lombok=False):
        s.r=random.Random(seed); s.types={}; s.next=0; s.log=[]; s.lombok=lombok
        # One type for each method name: an override has to agree.
        s.returns={m:s.r.choice(list(RETURNS)) for m in ('m0','m1','m2','m3')}
        # Types that are gone, which others may still name.
        s.dead={}
        for mod,n in ('lib',16),('app',9):
            for _ in range(n): s.add(mod)
        if lombok: s.sanitize()
        for t in list(s.types.values()):
            for _ in range(s.r.randint(0,3)): s.use(t)
            if lombok: t.uses=[u for u in t.uses if u[0]!='field' or u[2] not in {f for x in s.lineage(s.types[u[1]]) for f in x.private}]
            if lombok:
                for _ in range(s.r.randint(0,2)): s.use_lombok(t)

    def sanitize(s):
        """Makes what Lombok is told fit together, so that the project builds to start with."""
        for t in sorted(s.types.values(),key=lambda t:-t.id):
            parent=s.types.get(t.sup)
            if 'RequiredArgsConstructor' in t.notes and 'NoArgsConstructor' in t.notes: t.notes.discard('RequiredArgsConstructor')
            if 'NoArgsConstructor' in t.notes and t.notes&{'Builder','With'}: t.notes.add('AllArgsConstructor')
            if parent is None: continue
            t.notes.discard('Value')
            parent.notes.discard('Value')
            if 'SuperBuilder' in t.notes: parent.notes.add('SuperBuilder'); parent.notes.discard('Builder'); t.notes.discard('Builder')
            if parent.notes&{'AllArgsConstructor','RequiredArgsConstructor','Data','Builder','With','SuperBuilder'}: parent.notes.add('NoArgsConstructor')

    # What may be seen from where.
    def sees(s,a,b):
        if b.host is not None: return a.mod==b.mod and a.pkg==b.pkg
        return a.mod=='app' or b.mod=='lib'
    def full(s,t): return t.pkg+'.'+t.name
    def pick(s,t,kinds,older=False):
        c=[o for o in s.types.values() if o.kind in kinds and o.id!=t.id and s.sees(t,o) and (not older or o.id<t.id)]
        return s.r.choice(c) if c else None
    def lineage(s,t):
        out=[]; todo=[t]
        while todo:
            x=todo.pop(); out.append(x)
            todo+= [s.types[i] for i in ([x.sup] if x.sup is not None else [])+x.ifs if i in s.types]
        return out
    def free(s,mod,pkg,name): return not any(o.pkg==pkg and o.name==name for o in s.types.values())

    def add(s,mod,pkg=None,name=None,kind=None):
        r=s.r
        for _ in range(20):
            p=pkg or r.choice(PACKAGES[mod]); n=name or r.choice(NAMES)
            if s.free(mod,p,n): break
        else: return None
        kind=kind or r.choices(['class','interface','enum','record','anno','abstract'],[10,4,2,1,2,2])[0]
        t=Type(s.next,mod,p,n,kind); s.next+=1
        if kind in ('class','abstract') and r.random()<.7:
            o=s.pick(t,['class','abstract'],True)
            if o and o.host is None: t.sup=o.id
        if kind in ('class','abstract','interface','enum','record') and r.random()<.4:
            o=s.pick(t,['interface'],True)
            if o: t.ifs=[o.id]
        if kind not in ('anno',):
            for i in range(r.randint(0,2)): t.consts[r.choice(['K0','K1','K2'])]=r.choice(['1','"c"','2L'])
            for i in range(r.randint(1,3)): t.methods[r.choice(['m0','m1','m2','m3'])]=1
        if kind=='interface' and r.random()<.3: t.abstract='must'; t.methods={}
        if kind in ('class','abstract'):
            for i in range(r.randint(0,2)): t.fields[r.choice(['f0','f1'])]=r.choice(['int','String','long'])
            if r.random()<.3: t.nested[r.choice(['Inner','Part'])]=r.choice([True,True,False])
        if kind=='class' and r.random()<.15:
            host=s.pick(t,['class'])
            if host and host.host is None and host.mod==mod:
                if s.free(mod,host.pkg,t.name): t.pkg,t.host=host.pkg,host.id
        if s.lombok and kind in LOMBOK:
            if kind=='record' or kind=='enum': pass
            elif not t.fields: t.fields[r.choice(['f0','f1'])]=r.choice(['int','String','long'])
            for i in range(r.choice([0,1,1,2])): t.notes.add(r.choice(LOMBOK[kind]))
            t.private|={f for f in t.fields if r.random()<.6}
        s.types[t.id]=t
        return t

    def use_lombok(s,t):
        """Something in `t` that calls what Lombok writes for another type."""
        r=s.r
        if t.kind in ('anno','twin'): return
        c=[o for o in s.types.values() if o.kind in LOMBOK and o.id!=t.id and s.sees(t,o) and o.notes]
        if not c: return
        o=r.choice(c); has={n.split('(')[0] for x in s.lineage(o) for n in x.notes}
        def having(*notes): return sorted({f for x in s.lineage(o) if {n.split('(')[0] for n in x.notes}&set(notes) for f in x.fields})
        mine=sorted(o.fields); member={'getter':having('Getter','Data','Value'),'setter':having('Setter','Data'),'with':mine if 'With' in o.notes else [],
                                      'fields':mine if 'FieldNameConstants' in o.notes else []}
        how=['getter']*4*bool(member['getter'])+['setter']*2*bool(member['setter'])+['with']*bool(member['with'])+['fields']*2*bool(member['fields'])
        if o.notes&{'Builder','SuperBuilder','Value'} and o.kind!='abstract': how+=['builder']*3; member['builder']=['a'] if o.kind=='record' else mine
        if o.notes&{'AllArgsConstructor','Value'} and o.kind=='class': how+=['all']
        how+=['val']
        what=r.choice(how); c=member.get(what) or [None]
        t.uses.append((what,o.id,r.choice(c),r.choice(['one','one','all','full'])))

    def use(s,t):
        """Something in `t` that names another type."""
        r=s.r
        if t.kind=='anno': return
        how=r.choice(['call','call','call','const','const','const','const','static','star','field','field','import','jdk','jdk','enum','over','lambda','box','nested','anon','anno','new','instance','type','thrown'])
        kinds={'enum':['enum'],'over':['class','abstract','interface'],'lambda':['interface'],'box':['class','abstract','interface'],
               'nested':['class','abstract'],'anon':['abstract','interface','class'],'anno':['anno'],'new':['class']}.get(how,['class','abstract','interface','enum','record'])
        if how=='jdk': t.uses.append((how,None,r.choice(['Objects','List','Set','Thread']),'all')); return
        o=s.pick(t,kinds)
        if not o or how=='lambda' and not s.functional(o): return
        member=None
        if how=='call' or how=='field' or how in ('const','static','star'):
            attr={'call':'methods','field':'fields'}.get(how,'consts')
            have=sorted({m for x in s.lineage(o) for m in getattr(x,attr) if attr!='consts' or x.kind!='enum' or x.id==o.id})
            if not have: return
            member=r.choice(have)
        if how=='nested':
            have=[n for n,static in o.nested.items() if static]
            if not have: return
            member=r.choice(have)
        style=r.choice(['one','one','all','all','full'])
        # A wildcard loses to the same name in one's own package: not one to start with.
        if style=='all' and o.pkg!=t.pkg and any(x.name==o.name and x.pkg==t.pkg for x in s.types.values()): style='one'
        t.uses.append((how,o.id,member,style))

    def functional(s,o):
        line=s.lineage(o)
        return o.abstract is not None and len(line)==1 and not o.methods and not o.over and not o.box

    # Sources.
    def path(s,t):
        t=s.types[t.host] if t.host is not None else t
        if t.kind=='twin': return f'{t.mod}/src/main/java/{t.pkg.replace(".","/")}/Twin{t.id}.java'
        return f'{t.mod}/src/main/java/{t.pkg.replace(".","/")}/{t.name}.java'
    def files(s):
        out={'lib/src/main/java/p/Box.java':BOX}; units={}
        for t in s.types.values(): units.setdefault(s.path(t),[]).append(t)
        for path,types in units.items():
            types.sort(key=lambda t:(t.host is not None,t.id)); imports=set(); bodies=[s.render(t,imports) for t in types]
            out[path]=f'package {types[0].pkg};\n'+''.join(f'import {i};\n' for i in sorted(imports))+''.join(bodies)
        return out

    def name(s,t,o,style,imports):
        """How `t` writes the name of `o`."""
        if o.host is not None: return o.name
        # A name the file or its package declares wins over an import.
        if style=='full' or o.pkg!=t.pkg and (o.name==t.name or any(x.name==o.name and s.path(x)==s.path(t) for x in s.types.values())) or style=='all' and o.name in TAKEN: return s.full(o)
        # Two of one name would not compile: the second is written out.
        if any(i.endswith('.'+o.name) and i!=s.full(o) and not i.startswith('static ') for i in imports): return s.full(o)
        if o.pkg!=t.pkg: imports.add(s.full(o) if style=='one' else o.pkg+'.*')
        return o.name

    def lombok_use(s,how,o,n,f):
        line=s.lineage(o); ty=next((x.fields[f] for x in line if f in x.fields),'int')
        cap=f[0].upper()+f[1:] if f else ''
        fluent=any('fluent' in a for x in line if f in x.fields for a in x.notes)
        if how=='getter': return f'{{ {n} x = null; sb.append(x.{f if fluent else "get"+cap}()); }}'
        if how=='setter': return f'{{ {n} x = null; if (x != null) x.{f if fluent else "set"+cap}({ZERO[ty]}); }}'
        if how=='with': return f'{{ {n} x = null; sb.append(x.with{cap}({ZERO[ty]})); }}'
        if how=='fields': return f'sb.append("" + {n}.Fields.{f});'
        if how=='builder': return f'sb.append({n}.builder().build());' if not f else f'sb.append({n}.builder().{f}({ZERO[ty]}).build());'
        if how=='all': return f'sb.append(new {n}({", ".join(ZERO[v] for k,v in sorted(o.fields.items()))}));'
        m=sorted(o.methods) or ['toString']
        return f'{{ {n} x = null; if (x != null) {{ val v = x.{m[0]}(); sb.append(v); }} }}'

    def render(s,t,imports):
        head=[]; body=[]; uses=[]
        parent=s.types.get(t.sup); ifs=[s.types[i] for i in t.ifs if i in s.types]
        gone=[i for i in ([t.sup] if t.sup is not None else [])+t.ifs if i not in s.types]
        ext=f' extends {s.name(t,parent,"one",imports)}' if parent else ''
        impl=', '.join(s.name(t,i,'one',imports) for i in ifs)
        for how,id,member,style in t.uses:
            if how=='jdk':
                imports.add('java.util.*')
                uses.append({'Objects':'sb.append(Objects.hash(1));','List':'{ List<String> x = null; sb.append(x); }','Set':'{ Set<String> x = Set.of(); sb.append(x); }','Thread':'sb.append(Thread.MAX_PRIORITY);'}[member]); continue
            # What is gone is still named, and the build fails.
            o=s.types.get(id) or s.dead[id]
            if how=='anno':
                a='@'+s.name(t,o,style,imports)
                if a not in head: head.append(a)
                continue
            n=s.name(t,o,style,imports)
            if how=='import': continue
            if how in ('getter','setter','with','fields','builder','all','val'):
                if how=='val': imports.add('lombok.val')
                uses.append(s.lombok_use(how,o,n,member)); continue
            # One static import of a name for a file: two would not compile.
            if how in ('static','star') and any(i.startswith('static ') and i.rsplit('.',1)[1] in (member,'*') for i in imports) or how=='star' and any(i.startswith('static ') for i in imports): how='const'
            if how=='call': uses.append(f'{{ {n} x = null; sb.append(x.{member}()); }}')
            elif how=='field': uses.append(f'{{ {n} x = null; sb.append(x.{member}); }}')
            elif how=='const': uses.append(f'sb.append("" + {n}.{member});')
            elif how=='static': imports.add(f'static {s.full(o) if o.host is None else o.pkg+"."+o.name}.{member}'); uses.append(f'sb.append("" + {member});')
            elif how=='star': imports.add(f'static {o.pkg}.{o.name}.*'); uses.append(f'sb.append("" + {member});')
            elif how=='enum': uses.append(f'{{ {n} x = null; if (x != null) switch (x) {{ case V0 -> sb.append(0); case V1 -> sb.append(1); default -> sb.append(2); }} }}')
            elif how=='over': uses.append(f'{{ {n} x = null; sb.append(x.over("a")); }}')
            elif how=='lambda': uses.append(f'{{ {n} x = () -> {{ }}; sb.append(x); }}')
            elif how=='box': uses.append(f'{{ {n} x = null; var v = x.box().get(); sb.append(v); }}')
            elif how=='nested': uses.append(f'sb.append(new {n}.{member}());')
            elif how=='anon': uses.append(f'sb.append(new {n}() {{ public void must() {{ }} }});')
            elif how=='new': uses.append(f'sb.append(new {n}());')
            elif how=='instance': uses.append(f'{{ Object x = sb; if (x instanceof {n}) sb.append(1); }}')
            elif how=='type': uses.append(f'{{ {n} x = null; Object y = x; sb.append(y); }}')
            elif how=='thrown': uses.append(f'{{ java.util.List<{n}> x = null; if (x != null) for (var y : x) sb.append(y); }}')
        if gone: uses.append(f'Gone{gone[0]}.gone();')
        for a in sorted(t.notes):
            simple=a.split('(')[0]
            where='lombok.experimental.' if simple in ('SuperBuilder','Accessors','FieldNameConstants','UtilityClass') else 'lombok.'
            if simple in ('SuperBuilder',): where='lombok.experimental.'
            if simple in ('Accessors','SuperBuilder','FieldNameConstants'):
                where={'Accessors':'lombok.experimental.','SuperBuilder':'lombok.experimental.','FieldNameConstants':'lombok.experimental.'}[simple]
            if t.id%3==0: imports.add(where+'*'); head.append('@'+a)
            elif any(i.endswith('.'+simple) and i!=where+simple for i in imports) or t.name==simple or s.lombok and any(x.name==simple and x.pkg==t.pkg for x in s.types.values()): head.append('@'+where+a)
            else: imports.add(where+simple); head.append('@'+a)
        if t.deprecated: head.append('@Deprecated')
        public='' if t.host is not None else 'public '
        if t.kind=='twin': return f'\nclass {t.name} {{ }}\n'
        if t.kind=='anno':
            return f'\n@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.{t.retention})\n{public}@interface {t.name} {{ int v() default {t.lit}; }}\n'
        static='static ' if t.kind in ('interface',) else 'public static '
        for c,v in sorted(t.consts.items()):
            body.append(f'public static final {"int" if v.isdigit() else "long" if v.endswith("L") else "String"} {c} = {v};')
        for f,ty in sorted(t.fields.items()):
            body.append(f'{"private" if f in t.private else "public"} {ty} {f};')
        if t.delegate and t.kind=='class': body.append('@lombok.experimental.Delegate private final java.util.function.Supplier<String> delegate = () -> "d";')
        for m,lit in sorted(t.methods.items()):
            ret=s.returns[m]; value={'int':f'{lit}','long':f'{lit}L','String':f'"{lit}"','Integer':f'{lit}','Object':f'"{lit}"'}[ret]
            body.append(f'{"default " if t.kind=="interface" else "public "}{ret} {m}() {{ return {value}; }}')
        d='default ' if t.kind=='interface' else 'public '
        if t.over: body.append(f'{d}int over(Object o) {{ return 1; }}')
        if t.over=='both': body.append(f'{d}long over(String o) {{ return 2; }}')
        if t.box: body.append(f'{d}p.Box<{t.box}> box() {{ return null; }}')
        if t.abstract and t.kind in ('interface','abstract'):
            body.append(('' if t.kind=='interface' else 'public abstract ')+f'void {t.abstract}();')
        for n,isstatic in sorted(t.nested.items()):
            body.append(f'public {"static " if isstatic else ""}class {n} {{ public int v() {{ return {t.lit}; }} }}')
        # There for whatever interface asks for it.
        if t.kind in ('class','record','enum'): body.append('public void must() { }')
        params='<T>' if t.generic and t.kind in ('class','interface') else ''
        run=''
        if uses:
            sig={'interface':'static String uses()'}.get(t.kind,'public String uses()')
            run=f'{sig} {{\n        var sb = new StringBuilder();\n        '+'\n        '.join(uses)+'\n        return sb.toString();\n    }'
            body.append(run)
        inner=''.join('\n    '+b for b in body)
        pre=''.join(h+'\n' for h in head)
        if t.kind=='enum': return f'\n{pre}{public}enum {t.name}{" implements "+impl if impl else ""} {{\n    {", ".join(t.values)};{inner}\n}}\n'
        if t.kind=='record': return f'\n{pre}{public}record {t.name}(int a){" implements "+impl if impl else ""} {{{inner}\n}}\n'
        if t.kind=='interface': return f'\n{pre}{public}interface {t.name}{params}{" extends "+impl if impl else ""} {{{inner}\n}}\n'
        mods=public+('abstract ' if t.kind=='abstract' else 'final ' if t.final else '')
        return f'\n{pre}{mods}class {t.name}{params}{ext}{" implements "+impl if impl else ""} {{{inner}\n}}\n'

    # Edits.
    def edit(s):
        r=s.r; what=r.choices(
            ['body','return','method','unmethod','const','unconst','field','unfield','hide','super','interface','over','box','abstract',
             'nested','unnested','generic','retention','value','final','deprecated','use','unuse','add','delete','forget','rename','move','shadow','pull','comment','cover','twin','lombok','delegate','uselombok'],
            [6,6,4,3,4,2,3,2,2,9,4,3,3,1,3,2,2,2,2,1,1,5,3,6,3,3,3,3,7,3,3,6,2]+([30,1,8] if s.lombok else [0,0,0]))[0]
        types=list(s.types.values())
        t=r.choice(types); kind=t.kind
        if what=='lombok' and kind in LOMBOK:
            if t.notes and r.random()<.45: t.notes.remove(r.choice(sorted(t.notes)))
            else: t.notes.add(r.choice(LOMBOK[kind]))
        elif what=='delegate' and kind=='class': t.delegate=not t.delegate
        elif what=='uselombok': s.use_lombok(t)
        elif what=='body' and t.methods: t.methods[r.choice(sorted(t.methods))]+=1
        elif what=='return' and t.methods: s.returns[r.choice(sorted(t.methods))]=r.choice(list(RETURNS))
        elif what=='method' and kind!='anno': t.methods[r.choice(['m0','m1','m2','m3'])]=1
        elif what=='unmethod' and t.methods: del t.methods[r.choice(sorted(t.methods))]
        elif what=='const' and kind!='anno': t.consts[r.choice(['K0','K1','K2'])]=r.choice(['1','2','"c"','"d"','2L','3L'])
        elif what=='unconst' and t.consts: del t.consts[r.choice(sorted(t.consts))]
        elif what=='field' and kind in ('class','abstract'): t.fields[r.choice(['f0','f1'])]=r.choice(['int','String','long'])
        elif what=='unfield' and t.fields: f=r.choice(sorted(t.fields)); del t.fields[f]; t.private.discard(f)
        elif what=='hide' and t.fields: t.private^={r.choice(sorted(t.fields))}
        elif what=='super' and kind in ('class','abstract'):
            o=s.pick(t,['class','abstract'],True); t.sup=o.id if o and o.host is None and r.random()<.8 else None
        elif what=='interface' and kind!='anno':
            o=s.pick(t,['interface'],True); t.ifs=[o.id] if o and o.id not in t.ifs else []
        elif what=='over' and kind in ('class','abstract','interface'): t.over=r.choice([True,'both','both',False])
        elif what=='box' and kind in ('class','abstract','interface'): t.box=r.choice(['Integer','String','Long',None])
        elif what=='abstract' and kind in ('abstract','interface'): t.abstract=None if t.abstract else r.choice(['must','must','other'])
        elif what=='nested' and kind in ('class','abstract'): t.nested[r.choice(['Inner','Part'])]=r.choice([True,True,False])
        elif what=='unnested' and t.nested: del t.nested[r.choice(sorted(t.nested))]
        elif what=='generic': t.generic=not t.generic
        elif what=='retention' and kind=='anno': t.retention=r.choice(['SOURCE','CLASS','RUNTIME']); t.lit+=r.randint(0,1)
        elif what=='value' and kind=='enum': t.values=r.choice([['V0','V1'],['V1','V0'],['V0','V1','V2'],['V2','V0','V1']])
        elif what=='final' and kind=='class': t.final=not t.final
        elif what=='deprecated': t.deprecated=not t.deprecated
        elif what=='use': s.use(t)
        elif what=='unuse' and t.uses: t.uses.pop(r.randrange(len(t.uses)))
        elif what=='add': s.add(r.choice(['lib','app']))
        elif what in ('delete','forget'):
            if len(types)<8: return s.edit()
            # Most of the time those that used it are edited too, as someone who means the build to pass would.
            s.dead[t.id]=s.types.pop(t.id)
            for o in list(s.types.values()):
                if o.host==t.id: s.dead[o.id]=s.types.pop(o.id)
            if what=='forget' or r.random()<.6: s.forget()
        elif what=='rename' and t.kind!='anno':
            n=r.choice(NAMES)
            if s.free(t.mod,t.pkg,n): t.name=n
        elif what=='move' and t.host is None and not any(o.host==t.id for o in types):
            p=r.choice(PACKAGES[t.mod])
            if s.free(t.mod,p,t.name): t.pkg=p
        elif what=='shadow':
            # A new file with a name that someone uses, in that one's own package.
            users=[(u,id) for u in types for h,id,m,st in u.uses if id in s.types]+[(u,None) for u in types for h,id,m,st in u.uses if h=='jdk']
            if not users: return
            u,id=r.choice(users)
            if id is None:
                n=s.add(u.mod,u.pkg,r.choice([m for h,i,m,st in u.uses if h=='jdk']),'class')
                if n: s.log.append(f'shadow jdk {n.mod}/{s.full(n)}')
                return
            o=s.types[id]
            n=s.add(u.mod,u.pkg,o.name,o.kind)
            if n: n.methods.update(o.methods); n.abstract=o.abstract; n.consts.update(o.consts); n.fields.update(o.fields); n.values=list(o.values); n.over=o.over; n.box=o.box; n.nested=dict(o.nested)
        elif what=='pull' and t.sup in s.types and t.methods:
            m=r.choice(sorted(t.methods)); s.types[t.sup].methods[m]=t.methods.pop(m)
        elif what=='comment': t.lit+=1
        elif what=='cover':
            # A private field with the name of an inherited one that somebody reads through this class.
            # From its own module: a private member is no part of what a module shows, and Gradle doesn't recompile
            # the users in another one either.
            read=[(s.types[i],m) for u in types for h,i,m,st in u.uses if h=='field' and i in s.types and s.types[i].mod==u.mod]
            read=[(o,m) for o,m in read if m not in o.fields and o.sup in s.types]
            if not read: return s.edit()
            t,f=r.choice(read); t.fields[f]='int'; t.private.add(f)
        elif what=='twin' and kind!='twin' and t.host is None:
            # A new file declaring a class that another file has.
            n=Type(s.next,t.mod,t.pkg,t.name,'twin'); s.next+=1; s.types[n.id]=n
        else: return s.edit()
        s.log.append(f'{what} {t.mod}/{s.full(t)}')

    def forget(s):
        """Drops what names a type or a member that is no longer there."""
        for t in s.types.values():
            if t.sup not in s.types: t.sup=None
            t.ifs=[i for i in t.ifs if i in s.types]
        for t in s.types.values():
            def there(u):
                how,id,member,style=u; o=s.types.get(id)
                if how=='jdk': return not any(x.name==member and x.pkg==t.pkg for x in s.types.values())
                if o is None or not s.sees(t,o): return False
                attr={'call':'methods','field':'fields','const':'consts','static':'consts','star':'consts'}.get(how)
                if attr: return any(member in getattr(x,attr) and member not in (x.private if attr=='fields' else ()) for x in s.lineage(o))
                if how=='nested': return o.nested.get(member) is True
                if how=='over': return any(x.over for x in s.lineage(o))
                if how=='box': return any(x.box for x in s.lineage(o))
                if how=='anon': return not o.final
                if how=='lambda': return s.functional(o)
                return True
            t.uses=[u for u in t.uses if there(u)]

def repair(P,d,javac,lombok):
    """Makes a project with Lombok build to start with, using `d` for scratch: a file with an error loses some of
    what it uses, then what Lombok was told."""
    for k in range(8):
        P.forget(); shutil.rmtree(d,ignore_errors=True); os.makedirs(d+'/o')
        for f,t in P.files().items(): os.makedirs(os.path.dirname(f'{d}/{f}'),exist_ok=True); open(f'{d}/{f}','w').write(t)
        errors=''
        for mod,cp in ('lib',''),('app',d+'/o/lib'):
            r=subprocess.run([javac,'-d',f'{d}/o/{mod}','-cp',lombok+os.pathsep+cp,'-processorpath',lombok,*glob.glob(f'{d}/{mod}/**/*.java',recursive=True)],capture_output=True,text=True)
            if r.returncode: errors=r.stderr; break
        if not errors: break
        bad={m.replace(os.sep,'/') for m in re.findall(re.escape(d)+r'.(\S+\.java):\d+: error',errors)}
        for t in P.types.values():
            if P.path(t) in bad:
                if k<4: t.uses=t.uses[:-1] if k<2 else []
                else:
                    t.notes=set()
                    if t.sup in P.types and k>4: t.sup=None
                    if k>5: t.ifs=[]
    shutil.rmtree(d,ignore_errors=True)
