# testchipip

Useful IP components for chips.
BAR projects generally use these components with [chipyard](https://chipyard.readthedocs.io).

## ``testchipip.boot``
* ``BootAddrReg``: periphery device intended for use with testchipip/bootrom
* ``TileResetCtrl``: memory-mapped Tile-reset registers
* ``CustomBootPin``: I/O for setting non-default boot address to ``BootAddrReg``

## ``testchipip.clocking``
* ``ClockGates, ClockMuxes, ClockDividers``, etc.
* ``ResetSynchronizer``s

## ``testchipip.cosim``
* ``SpikeCosim``: Spike-based cosimulation model
* ``TraceIO``: Utilities for pulling instruction traces out of SoCs
* ``Dromajo``: DEPRECATED Dromajo cosimulation model

## ``testchipip.ctc``
* ``CTC``: Simple, 32-bit chip-to-chip interface
* ``CTCMem``: SerialRAM-like backing memory for CTC

## ``testchipip.dram``
* ``SimDRAM``: DRAMSim-backed AXI-4 memory model
* ``SimTLMem``: Magic TileLink memory

## ``testchipip.iceblk``
* ``IceBlk``: Peripheral block device for FireSim

## ``testchipip.serdes``
* ``GenericSerdesser``: Generic Decoupled bidirectional Serdes generators
* ``TLSerdesser``: TileLink bi-directional serializer
* ``PeripheryTLSerial``: Attaches TLSerdesser to chip buses
* ``SerialWidthAdapter``: Converts between serial interfaces of different widths

## ``testchipip.soc``
* ``OffchipBus``: Custom bus for interfacing with off-chip memory
* ``OffchipRouter``: Routes requests to the die-to-die ports
* ``Scratchpad``: TileLink SRAM-backed on-chip scratchpad memory
* ``SimDTM``: Simulation model for interacting with on-chip debug module
* ``TLNetwork``: DEPRECATED mechanism for creating a TileLink network-on-chip. Use Constellation NoC instead

## ``testchipip.spi``
* ``SimSPIFlashModel``: Simulation model for SPI flash memory
* ``SPIToSerial``: Converts SPI to a chip's serial interface, with the protocol under [TSI over SPI](#tsi-over-spi)

## ``testchipip.tsi``
* ``TSIToTileLink``: Converts a TSI master to a TileLink master
* ``SimTSI``: Simulation model for interacting with a TSI interface
* ``TSIHarness``: Utilities for attaching TSI-simulation devices to a TestHarness
* ``PeripheryUARTTSI``: Attaches a TSI-over-UART interface to a bringup FPGA or chip
* ``PeripherySPITSI``: Attaches a TSI-over-SPI interface to a bringup FPGA or chip

### TSI over SPI
The port is an SPI subordinate in mode 0, most significant bit first. Each frame is one TSI command. The host lowers CSn, sends the frame, keeps SCK running until it has the whole reply, and then raises CSn. SCK may be as fast as the bus clock. CSn may only change while SCK is low, at least half an SCK period from any SCK edge, and has to stay high for at least 12 bus clocks between frames and after a reset. The bus may be at most 8 bytes wide.

| Bytes | Content, least significant byte first |
| --- | --- |
| 0 to 3 | 0 for a read, 1 for a write |
| 4 to 11 | Address, a multiple of 4 |
| 12 to 19 | LEN, the number of 32-bit words minus one, at most 1023 (4 KiB) |
| 20 and up | The data of a write |

The port answers with zero bytes until it sends 0x88. After a read, the data follows the 0x88. After a write, 0x88 means that all of the data was handed on, not that memory has acknowledged it.

A frame that is too long gets no answer, and neither does any later one until the bus is reset while CSn is high. The same holds after the host raises CSn too early, though part of a write may then be in memory. Two early cuts leave the port working. One in the first byte is ignored, and one in the last byte of a reply counts as a complete frame. If CSn is high for less than the 12 bus clocks, the port may miss a cut and take the next frame as the rest of the old one.

## ``testchipip.uart``
* ``UARTToSerial``: Converts UART to a chip's serial interface
* ``SimUART``: Simulation model for a chip's UART

## ``bootrom/``
* Custom BootROM for SoCs with extra bringup features

## ``uart_tsi``
* Host utility tool based on FESVR for interfacing with FPGA prototypes or test-chips using the TSI protocol over a UART physical interface

## Usage
Testchipip can be used in your project in one of two ways:
1) As an sbt subproject that depends on rocket-chip, as in [chipyard](https://github.com/ucb-bar/chipyard/)
2) As a maven dependency (e.g. write

```
libraryDependencies += "edu.berkeley.cs" %% "testchipip" % "1.0-020719-SNAPSHOT"
```
in your build.sbt). Check [sonatype](https://oss.sonatype.org/content/repositories/snapshots/edu/berkeley/cs/testchipip_2.12/) to see the latest published version.

