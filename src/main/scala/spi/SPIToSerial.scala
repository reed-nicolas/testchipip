package testchipip.spi

import chisel3._
import chisel3.util._
import freechips.rocketchip.util._
import sifive.blocks.devices.uart._
import testchipip.serdes.{SerialIO}

class SPISubordinateIO extends Bundle {
  val sck  = Input(Bool())
  val mosi = Input(Bool())
  val miso = Output(Bool())
  val csn  = Input(Bool())
}

class SPITx extends Module {
  val io = IO(new Bundle {
    val tx_dat = Flipped(Decoupled(UInt(8.W)))
    val tx_bit = Output(Bool())
  })

  val tx_cntr = RegInit(0.U(3.W))
  val tx_reg = RegInit(0.U(8.W))
  io.tx_bit := tx_reg(7)
  tx_cntr := tx_cntr + 1.U

  when (tx_cntr === 7.U) {
    io.tx_dat.ready := 1.B
    when (io.tx_dat.valid) {
      tx_reg := io.tx_dat.bits
    }.otherwise {
      tx_reg := 0.U
    }
  }.otherwise {
    io.tx_dat.ready := 0.B
    tx_reg := tx_reg << 1.U
  }
}

class SPIRx extends Module {
  val io = IO(new Bundle {
    val rx_dat = Decoupled(UInt(8.W))
    val rx_bit = Input(Bool())
  })

  val rx_cntr = RegInit(0.U(3.W))
  val rx_reg = RegInit(0.U(8.W))
  val rx_val_reg = RegInit(false.B)

  rx_reg := (rx_reg << 1) | io.rx_bit
  rx_cntr := rx_cntr + 1.U
  io.rx_dat.valid := rx_val_reg

  io.rx_dat.bits := rx_reg
  when (rx_cntr === 7.U) {
    rx_val_reg := 1.B
  }.otherwise {
    rx_val_reg := 0.B
  }
}

class SPIToSerial(nEntries: Int, maxBytes: Int = 4096) extends Module {
  val io = IO(new Bundle {
    val spi = new SPISubordinateIO
    val serial = new SerialIO(8)
    val dropped = Output(Bool()) // No flow control, so dropping a beat means we're screwed
  })

  val spi_rst = io.spi.csn.asAsyncReset
  // Handle Clock domain crossing from SPI to Uncore domain
  val rxq = Module(new AsyncQueue(UInt(8.W), new AsyncQueueParams(depth=nEntries)))
  val txq = Module(new AsyncQueue(UInt(9.W), new AsyncQueueParams(depth=nEntries)))

  val txclk = (~io.spi.sck).asClock
  val rxclk = (io.spi.sck).asClock
  rxq.io.enq_clock := rxclk
  rxq.io.enq_reset := false.B
  rxq.io.deq_clock := clock
  rxq.io.deq_reset := reset

  txq.io.enq_clock := clock
  txq.io.enq_reset := reset
  txq.io.deq_clock := txclk
  txq.io.deq_reset := false.B
  
  // Connect to TSI
  val dropped = RegInit(false.B)
  io.dropped := dropped
  
  // SPI has no flow control, so whole frames of up to maxBytes of data are buffered. A longer frame, or
  // one that CSn cuts off before its reply is out, raises dropped. From then on the port passes nothing
  // on and stays silent until reset, which has to come while CSn is high. See the README for the protocol.
  val csn = SynchronizerShiftReg(io.spi.csn, 3)
  val rxBuf = Module(new Queue(UInt(8.W), maxBytes + 20, useSyncReadMem = true))
  val rspBuf = Module(new Queue(UInt(8.W), maxBytes, useSyncReadMem = true))
  rspBuf.io.enq <> io.serial.in

  val s_tx_idle :: s_tx_start :: s_tx_reply :: Nil = Enum(3)
  val tx_state = RegInit(s_tx_idle)
  val hdrBytes = RegInit(0.U(5.W))
  val len = Reg(UInt(64.W)) // the last 8 header bytes
  val left = RegInit(0.U((log2Ceil(maxBytes) + 1).W)) // write data to forward or reply bytes to collect
  val busy = RegInit(false.B)
  val nextLen = Cat(rxBuf.io.deq.bits, len(63, 8))
  val tooLong = rxBuf.io.deq.valid && hdrBytes === 19.U && nextLen >= (maxBytes / 4).U
  val cutOff = csn && (hdrBytes =/= 0.U || tx_state =/= s_tx_idle)
  when (tooLong || cutOff) { dropped := true.B }
  io.serial.out.valid := rxBuf.io.deq.valid && !tooLong && !dropped
  io.serial.out.bits := rxBuf.io.deq.bits
  rxBuf.io.deq.ready := (io.serial.out.ready && !tooLong) || dropped
  when (io.serial.out.fire) {
    when (hdrBytes =/= 20.U) {
      hdrBytes := hdrBytes + 1.U
      len := nextLen
      when (hdrBytes === 19.U) { left := (nextLen +& 1.U) << 2; busy := true.B }
    }.otherwise {
      left := left - 1.U
    }
  }
  when (io.serial.in.fire) { left := left - 1.U }

  // The top bit marks the last byte of a reply, and sent rises when that byte goes out
  val sent = withClockAndReset(txclk, spi_rst) { RegInit(false.B) }
  val replied = SynchronizerShiftReg(sent, 3)
  txq.io.enq.valid := false.B
  txq.io.enq.bits := Cat(rspBuf.io.count === 1.U, rspBuf.io.deq.bits)
  rspBuf.io.deq.ready := false.B
  switch (tx_state) {
    is (s_tx_idle) {
      when (busy && left === 0.U) {
        tx_state := s_tx_start
        busy := false.B
        hdrBytes := 0.U
      }
    }
    is (s_tx_start) {
      txq.io.enq.valid := true.B
      txq.io.enq.bits := Cat(!rspBuf.io.deq.valid, 0x88.U(8.W)) // Magic TX Start Pattern
      when (txq.io.enq.ready) { tx_state := s_tx_reply }
    }
    is (s_tx_reply) {
      txq.io.enq.valid := rspBuf.io.deq.valid
      rspBuf.io.deq.ready := txq.io.enq.ready
      when (replied) { tx_state := s_tx_idle }
    }
  }

  withClockAndReset(txclk, spi_rst) {
    val txm = Module(new SPITx)
    io.spi.miso := txm.io.tx_bit && !dropped
    txm.io.tx_dat <> txq.io.deq
    when (txq.io.deq.fire && txq.io.deq.bits(8)) { sent := true.B }
    //dontTouch(txm.io)
  }

  withClockAndReset(rxclk, spi_rst) {
    val rxm = Module(new SPIRx)
    rxBuf.io.enq <> rxq.io.deq
    rxq.io.enq <> rxm.io.rx_dat

    // RX State Machine
    val s_rx_header :: s_rx_readlen :: s_rx_data :: s_rx_done :: Nil = Enum(4)
    val tsi_read :: tsi_write :: Nil = Enum(2)
    val rx_state = RegInit(s_rx_header)
    val tsi_operation = RegInit(tsi_read)
    val packet_cntr = RegInit(0.U(64.W))
    val data_size = RegInit(VecInit(Seq.fill(8)(0.U(8.W))))

    when (rxm.io.rx_dat.valid) {
        packet_cntr := packet_cntr + 1.U

        // | CMD | ADDR % 32 | ADDR >> 32 | LEN % 32 | LEN >> 32 | DATA CHUNK 1 | DATA CHUNK 2 | ... | All chunks 32 bits
        when (rx_state === s_rx_header) {
            when (packet_cntr === 0.U) {
                when (rxm.io.rx_dat.bits === 0.U) { // For now only support read/write TSI commands so we only read the least significant command byte
                    tsi_operation := tsi_read
                }.otherwise {
                    tsi_operation := tsi_write
                }
            }.elsewhen (packet_cntr === 11.U) {
                rx_state := s_rx_readlen
                packet_cntr := 0.U
            }
        }.elsewhen (rx_state === s_rx_readlen) {
            when (packet_cntr === 0.U) {
                data_size(packet_cntr) := rxm.io.rx_dat.bits
            }.otherwise {
                data_size(packet_cntr) := rxm.io.rx_dat.bits
            }
            when (packet_cntr === 7.U) {
                when (tsi_operation === tsi_read) {
                    rx_state := s_rx_done
                }.otherwise {
                    rx_state := s_rx_data
                }
                packet_cntr := 0.U
            }
        }.elsewhen (rx_state === s_rx_data) {
            when ((packet_cntr >> 2.U === data_size.asUInt) && (packet_cntr(1, 0)).andR) {
                rx_state := s_rx_done
            }
        }.otherwise {
            rxq.io.enq.valid := false.B
        }
    }


    rxm.io.rx_bit := io.spi.mosi
    when (rxq.io.enq.valid) { assert(rxq.io.enq.ready) }
    //dontTouch(rxm.io)
  }
}
