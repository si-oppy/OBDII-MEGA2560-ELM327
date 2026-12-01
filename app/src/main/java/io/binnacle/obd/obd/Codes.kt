package io.binnacle.obd.obd

/** Generic SAE J2012 powertrain code descriptions (most common subset) plus common Chrysler/Jeep codes. */
object Codes {
    val map: Map<String, String> by lazy {
        RAW.lines().mapNotNull { l ->
            val i = l.indexOf('|'); if (i < 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
        }.toMap()
    }

    private const val RAW = """
P0010|Intake camshaft position actuator circuit (Bank 1)
P0011|Intake camshaft timing over-advanced (Bank 1)
P0012|Intake camshaft timing over-retarded (Bank 1)
P0013|Exhaust camshaft position actuator circuit (Bank 1)
P0014|Exhaust camshaft timing over-advanced (Bank 1)
P0016|Crankshaft/camshaft position correlation (Bank 1 Sensor A)
P0017|Crankshaft/camshaft position correlation (Bank 1 Sensor B)
P0018|Crankshaft/camshaft position correlation (Bank 2 Sensor A)
P0019|Crankshaft/camshaft position correlation (Bank 2 Sensor B)
P0020|Intake camshaft position actuator circuit (Bank 2)
P0021|Intake camshaft timing over-advanced (Bank 2)
P0022|Intake camshaft timing over-retarded (Bank 2)
P0024|Exhaust camshaft timing over-advanced (Bank 2)
P0030|HO2S heater control circuit (Bank 1 Sensor 1)
P0031|HO2S heater circuit low (Bank 1 Sensor 1)
P0032|HO2S heater circuit high (Bank 1 Sensor 1)
P0037|HO2S heater circuit low (Bank 1 Sensor 2)
P0038|HO2S heater circuit high (Bank 1 Sensor 2)
P0051|HO2S heater circuit low (Bank 2 Sensor 1)
P0052|HO2S heater circuit high (Bank 2 Sensor 1)
P0057|HO2S heater circuit low (Bank 2 Sensor 2)
P0058|HO2S heater circuit high (Bank 2 Sensor 2)
P0068|MAP/MAF – throttle position correlation
P0070|Ambient air temperature sensor circuit
P0071|Ambient air temperature sensor range/performance
P0087|Fuel rail/system pressure too low
P0088|Fuel rail/system pressure too high
P0100|Mass air flow circuit malfunction
P0101|Mass air flow circuit range/performance
P0102|Mass air flow circuit low input
P0103|Mass air flow circuit high input
P0105|MAP/barometric pressure circuit malfunction
P0106|MAP/barometric pressure circuit range/performance
P0107|MAP/barometric pressure circuit low input
P0108|MAP/barometric pressure circuit high input
P0110|Intake air temperature circuit malfunction
P0111|Intake air temperature circuit range/performance
P0112|Intake air temperature circuit low input
P0113|Intake air temperature circuit high input
P0115|Engine coolant temperature circuit malfunction
P0116|Engine coolant temperature circuit range/performance
P0117|Engine coolant temperature circuit low input
P0118|Engine coolant temperature circuit high input
P0119|Engine coolant temperature circuit intermittent
P0120|Throttle position sensor A circuit malfunction
P0121|Throttle position sensor A range/performance
P0122|Throttle position sensor A circuit low input
P0123|Throttle position sensor A circuit high input
P0125|Insufficient coolant temperature for closed loop
P0128|Coolant thermostat (coolant temp below regulating temperature)
P0130|O2 sensor circuit (Bank 1 Sensor 1)
P0131|O2 sensor circuit low voltage (Bank 1 Sensor 1)
P0132|O2 sensor circuit high voltage (Bank 1 Sensor 1)
P0133|O2 sensor slow response (Bank 1 Sensor 1)
P0134|O2 sensor no activity (Bank 1 Sensor 1)
P0135|O2 sensor heater circuit (Bank 1 Sensor 1)
P0136|O2 sensor circuit (Bank 1 Sensor 2)
P0137|O2 sensor circuit low voltage (Bank 1 Sensor 2)
P0138|O2 sensor circuit high voltage (Bank 1 Sensor 2)
P0139|O2 sensor slow response (Bank 1 Sensor 2)
P0140|O2 sensor no activity (Bank 1 Sensor 2)
P0141|O2 sensor heater circuit (Bank 1 Sensor 2)
P0150|O2 sensor circuit (Bank 2 Sensor 1)
P0151|O2 sensor circuit low voltage (Bank 2 Sensor 1)
P0152|O2 sensor circuit high voltage (Bank 2 Sensor 1)
P0153|O2 sensor slow response (Bank 2 Sensor 1)
P0154|O2 sensor no activity (Bank 2 Sensor 1)
P0155|O2 sensor heater circuit (Bank 2 Sensor 1)
P0156|O2 sensor circuit (Bank 2 Sensor 2)
P0157|O2 sensor circuit low voltage (Bank 2 Sensor 2)
P0158|O2 sensor circuit high voltage (Bank 2 Sensor 2)
P0160|O2 sensor no activity (Bank 2 Sensor 2)
P0161|O2 sensor heater circuit (Bank 2 Sensor 2)
P0171|System too lean (Bank 1)
P0172|System too rich (Bank 1)
P0174|System too lean (Bank 2)
P0175|System too rich (Bank 2)
P0181|Fuel temperature sensor A range/performance
P0191|Fuel rail pressure sensor range/performance
P0196|Engine oil temperature sensor range/performance
P0201|Injector circuit – cylinder 1
P0202|Injector circuit – cylinder 2
P0203|Injector circuit – cylinder 3
P0204|Injector circuit – cylinder 4
P0205|Injector circuit – cylinder 5
P0206|Injector circuit – cylinder 6
P0207|Injector circuit – cylinder 7
P0208|Injector circuit – cylinder 8
P0218|Transmission fluid over temperature
P0219|Engine overspeed condition
P0220|Throttle position sensor B circuit
P0221|Throttle position sensor B range/performance
P0222|Throttle position sensor B circuit low
P0223|Throttle position sensor B circuit high
P0230|Fuel pump primary circuit
P0261|Cylinder 1 injector circuit low
P0300|Random/multiple cylinder misfire detected
P0315|Crankshaft position system variation not learned
P0320|Ignition/distributor engine speed input circuit
P0325|Knock sensor 1 circuit (Bank 1)
P0326|Knock sensor 1 range/performance (Bank 1)
P0327|Knock sensor 1 circuit low (Bank 1)
P0328|Knock sensor 1 circuit high (Bank 1)
P0330|Knock sensor 2 circuit (Bank 2)
P0332|Knock sensor 2 circuit low (Bank 2)
P0335|Crankshaft position sensor A circuit
P0336|Crankshaft position sensor A range/performance
P0337|Crankshaft position sensor A circuit low
P0338|Crankshaft position sensor A circuit high
P0339|Crankshaft position sensor A intermittent
P0340|Camshaft position sensor A circuit (Bank 1)
P0341|Camshaft position sensor A range/performance (Bank 1)
P0344|Camshaft position sensor A intermittent (Bank 1)
P0345|Camshaft position sensor A circuit (Bank 2)
P0346|Camshaft position sensor A range/performance (Bank 2)
P0351|Ignition coil A primary/secondary circuit
P0352|Ignition coil B primary/secondary circuit
P0353|Ignition coil C primary/secondary circuit
P0354|Ignition coil D primary/secondary circuit
P0355|Ignition coil E primary/secondary circuit
P0356|Ignition coil F primary/secondary circuit
P0365|Camshaft position sensor B circuit (Bank 1)
P0390|Camshaft position sensor B circuit (Bank 2)
P0400|EGR flow malfunction
P0401|EGR flow insufficient
P0402|EGR flow excessive
P0403|EGR circuit malfunction
P0404|EGR circuit range/performance
P0411|Secondary air injection incorrect flow
P0420|Catalyst system efficiency below threshold (Bank 1)
P0421|Warm-up catalyst efficiency below threshold (Bank 1)
P0430|Catalyst system efficiency below threshold (Bank 2)
P0431|Warm-up catalyst efficiency below threshold (Bank 2)
P0440|Evaporative emission system malfunction
P0441|Evaporative emission system incorrect purge flow
P0442|Evaporative emission system leak detected (small leak)
P0443|Evaporative emission purge control valve circuit
P0446|Evaporative emission vent control circuit
P0449|Evaporative emission vent valve/solenoid circuit
P0451|Evaporative emission pressure sensor range/performance
P0452|Evaporative emission pressure sensor low input
P0453|Evaporative emission pressure sensor high input
P0455|Evaporative emission system leak detected (large leak)
P0456|Evaporative emission system leak detected (very small leak)
P0457|Evaporative emission leak detected (fuel cap loose/off)
P0460|Fuel level sensor circuit
P0461|Fuel level sensor circuit range/performance
P0462|Fuel level sensor circuit low
P0463|Fuel level sensor circuit high
P0480|Cooling fan 1 control circuit
P0481|Cooling fan 2 control circuit
P0500|Vehicle speed sensor malfunction
P0501|Vehicle speed sensor range/performance
P0505|Idle air control system malfunction
P0506|Idle control system RPM lower than expected
P0507|Idle control system RPM higher than expected
P0513|Invalid SKIM key (immobilizer)
P0516|Battery temperature sensor circuit low
P0520|Engine oil pressure sensor/switch circuit
P0521|Engine oil pressure sensor/switch range/performance
P0522|Engine oil pressure sensor/switch low voltage
P0523|Engine oil pressure sensor/switch high voltage
P0524|Engine oil pressure too low
P0532|A/C refrigerant pressure sensor circuit low
P0533|A/C refrigerant pressure sensor circuit high
P0551|Power steering pressure sensor range/performance
P0562|System voltage low
P0563|System voltage high
P0571|Brake switch A circuit
P0572|Brake switch A circuit low
P0573|Brake switch A circuit high
P0579|Cruise control multi-function input A range/performance
P0600|Serial communication link malfunction
P0601|Internal control module memory checksum error
P0602|Control module programming error
P0603|Internal control module keep-alive memory error
P0604|Internal control module RAM error
P0605|Internal control module ROM error
P0606|Control module processor fault
P0607|Control module performance
P0620|Generator control circuit
P0622|Generator field control circuit
P0627|Fuel pump control circuit open
P0628|Fuel pump control circuit low
P0629|Fuel pump control circuit high
P0638|Throttle actuator control range/performance (Bank 1)
P0641|Sensor reference voltage A circuit open
P0642|Sensor reference voltage A circuit low
P0643|Sensor reference voltage A circuit high
P0651|Sensor reference voltage B circuit open
P0652|Sensor reference voltage B circuit low
P0653|Sensor reference voltage B circuit high
P0685|ECM/PCM power relay control circuit open
P0688|ECM/PCM power relay sense circuit low
P0700|Transmission control system (MIL request)
P0705|Transmission range sensor circuit (PRNDL input)
P0706|Transmission range sensor range/performance
P0710|Transmission fluid temperature sensor circuit
P0711|Transmission fluid temperature sensor range/performance
P0712|Transmission fluid temperature sensor low input
P0713|Transmission fluid temperature sensor high input
P0715|Input/turbine speed sensor circuit
P0717|Input/turbine speed sensor no signal
P0720|Output speed sensor circuit
P0722|Output speed sensor no signal
P0725|Engine speed input circuit
P0730|Incorrect gear ratio
P0731|Gear 1 incorrect ratio
P0732|Gear 2 incorrect ratio
P0733|Gear 3 incorrect ratio
P0734|Gear 4 incorrect ratio
P0735|Gear 5 incorrect ratio
P0740|Torque converter clutch circuit
P0741|Torque converter clutch performance or stuck off
P0743|Torque converter clutch electrical
P0748|Pressure control solenoid A electrical
P0750|Shift solenoid A
P0755|Shift solenoid B
P0760|Shift solenoid C
P0765|Shift solenoid D
P0780|Shift malfunction
P0868|Transmission fluid pressure low
P0882|TCM power input signal low
P0883|TCM power input signal high
P0884|TCM power input signal intermittent
P0925|Gear shift reverse actuator circuit
P0930|Gear shift interlock control circuit
P0A0F|Engine failed to start
P1128|Closed loop fueling not achieved (Bank 1) [Chrysler]
P1129|Closed loop fueling not achieved (Bank 2) [Chrysler]
P1192|Inlet air temperature sensor circuit low [Chrysler]
P1193|Inlet air temperature sensor circuit high [Chrysler]
P1281|Engine is cold too long [Chrysler]
P1282|Fuel pump relay control circuit [Chrysler]
P1294|Target idle not reached [Chrysler]
P1388|Auto shutdown relay control circuit [Chrysler]
P1389|No ASD relay output voltage at PCM [Chrysler]
P1398|Mis-fire adaptive numerator at limit [Chrysler]
P1491|Radiator fan control relay circuit [Chrysler]
P1495|Leak detection pump solenoid circuit [Chrysler]
P1496|5 volt supply output too low [Chrysler]
P1521|Incorrect engine oil type [Chrysler]
P1572|Brake pedal stuck on [Chrysler]
P1593|Speed control switch stuck [Chrysler]
P1602|PCM not programmed [Chrysler]
P1603|PCM internal dual-port RAM communication [Chrysler]
P1684|Battery disconnected within last 50 starts [Chrysler]
P1687|No cluster bus message [Chrysler]
P1693|DTC detected in companion module [Chrysler]
P1698|No CCD/CAN messages from TCM [Chrysler]
P1745|Transmission line pressure too high for too long [Chrysler]
P1775|Solenoid switch valve latched in TCC position [Chrysler]
P1776|Solenoid switch valve latched in LR position [Chrysler]
P2004|Intake manifold runner control stuck open (Bank 1)
P2008|Intake manifold runner control circuit open (Bank 1)
P2096|Post catalyst fuel trim system too lean (Bank 1)
P2097|Post catalyst fuel trim system too rich (Bank 1)
P2098|Post catalyst fuel trim system too lean (Bank 2)
P2099|Post catalyst fuel trim system too rich (Bank 2)
P2101|Throttle actuator control motor circuit range/performance
P2110|Throttle actuator control system – forced limited RPM
P2111|Throttle actuator control system stuck open
P2112|Throttle actuator control system stuck closed
P2118|Throttle actuator control motor current range/performance
P2122|Throttle/pedal position sensor D circuit low
P2123|Throttle/pedal position sensor D circuit high
P2127|Throttle/pedal position sensor E circuit low
P2128|Throttle/pedal position sensor E circuit high
P2135|Throttle/pedal position sensor A/B voltage correlation
P2138|Throttle/pedal position sensor D/E voltage correlation
P2173|High airflow / vacuum leak detected
P2181|Cooling system performance
P2195|O2 sensor signal stuck lean (Bank 1 Sensor 1)
P2196|O2 sensor signal stuck rich (Bank 1 Sensor 1)
P2197|O2 sensor signal stuck lean (Bank 2 Sensor 1)
P2198|O2 sensor signal stuck rich (Bank 2 Sensor 1)
P2270|O2 sensor signal stuck lean (Bank 1 Sensor 2)
P2271|O2 sensor signal stuck rich (Bank 1 Sensor 2)
P2272|O2 sensor signal stuck lean (Bank 2 Sensor 2)
P2273|O2 sensor signal stuck rich (Bank 2 Sensor 2)
P2302|Ignition coil A secondary circuit
P2305|Ignition coil B secondary circuit
P2308|Ignition coil C secondary circuit
P2311|Ignition coil D secondary circuit
P2314|Ignition coil E secondary circuit
P2317|Ignition coil F secondary circuit
P2400|EVAP leak detection pump control circuit
P2401|EVAP leak detection pump control circuit low
P2402|EVAP leak detection pump control circuit high
P2418|EVAP switching valve control circuit
P2422|EVAP vent valve stuck closed
P2503|Charging system voltage high
P2610|ECM/PCM internal engine off timer performance
P2646|Rocker arm actuator system performance or stuck off (Bank 1)
P2647|Rocker arm actuator system stuck on (Bank 1)
P2648|Rocker arm actuator control circuit low (Bank 1)
P2649|Rocker arm actuator control circuit high (Bank 1)
P2650|Rocker arm actuator system performance or stuck off (Bank 2)
P2651|Rocker arm actuator system stuck on (Bank 2)
P3400|Cylinder deactivation system (Bank 1)
U0001|High speed CAN communication bus
U0100|Lost communication with ECM/PCM
U0101|Lost communication with TCM
U0121|Lost communication with ABS control module
U0140|Lost communication with body control module
U0151|Lost communication with restraints control module
U0155|Lost communication with instrument panel cluster
U0164|Lost communication with HVAC control module
U0168|Lost communication with vehicle security control module
U0184|Lost communication with radio
U0401|Invalid data received from ECM/PCM
U0402|Invalid data received from TCM
U0415|Invalid data received from ABS control module
U1110|Lost vehicle speed messages
U1412|Implausible vehicle speed signal received
C0035|Left front wheel speed sensor circuit
C0040|Right front wheel speed sensor circuit
C0045|Left rear wheel speed sensor circuit
C0050|Right rear wheel speed sensor circuit
C0110|ABS pump motor circuit
C0121|ABS valve relay circuit
C0561|ABS/ESP system disabled
C1014|ABS pump motor control circuit [Chrysler]
B1A00|Customer configuration not programmed
"""
}
