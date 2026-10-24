#!/usr/bin/env python3
"""Fresh-JVM startup benchmark. Does not evict OS caches; never labels results cold-disk."""
import argparse, base64, hashlib, json, math, os, pathlib, random, re, shutil, statistics, subprocess, time

ROOT = pathlib.Path(__file__).resolve().parents[1]

def encode(value):
    return base64.urlsafe_b64encode(str(value).encode()).decode().rstrip('=')

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--agent', type=pathlib.Path, required=True)
    parser.add_argument('--baseline-agent', type=pathlib.Path)
    parser.add_argument('--runs', type=int, default=10)
    parser.add_argument('--counts', default='100,500,2000')
    parser.add_argument('--springboot', type=pathlib.Path)
    parser.add_argument('--output', type=pathlib.Path, required=True)
    parser.add_argument('--seed', type=int, default=262)
    parser.add_argument('--profile', action='store_true', help='Separate JFR run; not comparable to timing-only runs')
    args = parser.parse_args()
    java_home = pathlib.Path(os.environ['JAVA_HOME'])
    java, javac = str(java_home / 'bin/java'), str(java_home / 'bin/javac')
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=False)
    metadata = {'java':subprocess.check_output([java, '-version'],stderr=subprocess.STDOUT,text=True), 'agents':{}}
    for label in ['agent', 'baseline_agent']:
        original = getattr(args, label)
        if original:
            frozen = output / (label + '.jar'); shutil.copy2(original, frozen)
            setattr(args, label, frozen)
            metadata['agents'][label] = {'source':str(original.resolve()),'sha256':hashlib.sha256(frozen.read_bytes()).hexdigest()}
    (output/'metadata.json').write_text(json.dumps(metadata,indent=2))
    counts = [int(value) for value in args.counts.split(',') if value]
    src = output / 'sources'; classes = output / 'classes'; src.mkdir(); classes.mkdir()
    if counts:
        sources = []
        for number in range(max(counts)):
            pkg = f'scale.domain{number % 4}'; directory = src / pkg.replace('.', '/'); directory.mkdir(parents=True, exist_ok=True)
            file = directory / f'C{number}.java'
            methods = '\n'.join(f'public int m{i}(int x) {{ int y=x+{i}; if(y>10)y-=2; return y; }}' for i in range(20))
            file.write_text(f'package {pkg}; public class C{number} {{ {methods} }}'); sources.append(file)
        probe = src / 'Probe.java'
        probe.write_text('''package startup; public class Probe { public static void main(String[] args) throws Exception {
long start=System.nanoTime(); for(int i=0;i<Integer.parseInt(args[0]);i++)
Class.forName("scale.domain"+(i%4)+".C"+i).getDeclaredConstructor().newInstance();
System.out.println("LOAD_MS="+(System.nanoTime()-start)/1000000); System.exit(0); }}''')
        sources.append(probe)
        argfile = output / 'javac.args'; argfile.write_text('\n'.join('"'+str(p)+'"' for p in sources))
        subprocess.run([javac, '-g', '-d', str(classes), '@'+str(argfile)], check=True)
    modes = ['none', 'empty', 'optimized', 'narrowed', 'lazy'] + (['baseline'] if args.baseline_agent else [])
    jobs = [(repeat, mode, str(count)) for repeat in range(args.runs) for mode in modes for count in counts]
    if args.springboot: jobs += [(repeat, mode, 'springboot') for repeat in range(args.runs) for mode in modes]
    random.Random(args.seed).shuffle(jobs)
    if args.profile: jobs = [(0, 'optimized', str(max(counts)) if counts else 'springboot')]
    results = []
    for repeat, mode, workload in jobs:
        run = output / f'{workload}-{mode}-{repeat}'; run.mkdir()
        cmd = [java, '-Xms256m', '-Xmx512m']
        if args.profile: cmd += [f'-XX:StartFlightRecording=filename={run}/startup.jfr,settings=profile,dumponexit=true']
        if mode != 'none':
            agent = args.baseline_agent if mode == 'baseline' else args.agent
            includes = 'com.github.redebug.sample' if workload == 'springboot' else 'scale'
            if mode == 'narrowed': includes += '.service' if workload == 'springboot' else '.domain0'
            if mode == 'empty': includes = ''
            opts = f'output64={encode(run)};include64={encode(includes)};port=0;token=startup-benchmark;diagnostics=true'
            if mode == 'lazy': opts += ';startupMode=lazy'
            cmd += [f'-javaagent:{agent.resolve()}={opts}']
        if workload == 'springboot': cmd += ['-jar', str(args.springboot.resolve()), '--server.port=0']
        else: cmd += ['-cp', str(classes), 'startup.Probe', workload]
        log = run / 'process.log'; start = time.monotonic(); measurement = None
        with log.open('w') as handle:
            process = subprocess.Popen(cmd, stdout=handle, stderr=subprocess.STDOUT)
            try:
                while time.monotonic()-start < 120:
                    text = log.read_text(errors='replace')
                    match = re.search(r'Started \S+ in ([\d.]+) seconds' if workload == 'springboot' else r'LOAD_MS=(\d+)', text)
                    if match:
                        measurement = {'round': repeat, 'mode': mode, 'workload': workload,
                            'wall_seconds': round(time.monotonic()-start, 4),
                            'app_reported_seconds': float(match[1]) / (1 if workload == 'springboot' else 1000)}
                        break
                    if process.poll() is not None: raise RuntimeError(f'Process exited before ready: {log}')
                    time.sleep(.01)
                if measurement is None: raise RuntimeError(f'Startup timeout: {log}')
            finally:
                if workload != 'springboot':
                    try: process.wait(timeout=2)
                    except subprocess.TimeoutExpired: process.terminate()
                elif process.poll() is None: process.terminate()
                try: process.wait(timeout=1)
                except subprocess.TimeoutExpired: process.kill(); process.wait()
        text = log.read_text(errors='replace')
        errors = text.count('Cannot instrument') + text.count('instrumentation degraded')
        measurement['errors'] = errors
        metrics = re.search(r'Instrumentation metrics (\{.*\})', text)
        if metrics: measurement['metrics'] = json.loads(metrics[1])
        results.append(measurement)
        (output/'results.json').write_text(json.dumps(results, indent=2))
        print(json.dumps(measurement), flush=True)
        if errors and mode != 'baseline': raise RuntimeError(f'Instrumentation failed: {log}')
    summary = []
    for workload in sorted({row['workload'] for row in results}):
        for mode in modes:
            samples = [row['wall_seconds'] for row in results if row['mode']==mode and row['workload']==workload]
            app = [row['app_reported_seconds'] for row in results if row['mode']==mode and row['workload']==workload]
            if not samples: continue
            summary.append({'workload':workload,'mode':mode,'runs':len(samples),
                'median_seconds':statistics.median(samples),'p95_seconds':sorted(samples)[math.ceil(len(samples)*.95)-1],
                'app_median_seconds':statistics.median(app)})
    (output/'summary.json').write_text(json.dumps({'profile':args.profile,'cache':'fresh JVM, uncontrolled OS cache','seed':args.seed,'rows':summary},indent=2))
    print('SUMMARY',json.dumps(summary),flush=True)

if __name__ == '__main__': main()
