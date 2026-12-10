/*
 * File     : FIXimulator.java
 *
 * Author   : Zoltan Feledy
 * 
 * Contents : This is the class that initializes the application.
 * 
 */

package edu.harvard.fas.zfeledy.fiximulator.core;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.file.Path;

import quickfix.Acceptor;
import quickfix.CompositeLogFactory;
import quickfix.ConfigError;
import quickfix.DefaultMessageFactory;
import quickfix.FieldConvertError;
import quickfix.FileLogFactory;
import quickfix.FileStoreFactory;
import quickfix.JdbcLogFactory;
import quickfix.LogFactory;
import quickfix.MessageFactory;
import quickfix.MessageStoreFactory;
import quickfix.ScreenLogFactory;
import quickfix.SessionSettings;
import quickfix.SocketAcceptor;
import edu.harvard.fas.zfeledy.fiximulator.core.marketdata.fast.FastMulticastPublisher;
import edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch.Itch50Encoder;
import edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch.ItchMarketDataPublisher;
import edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch.SoupBinTcpServer;

public class FIXimulator {
    private static final long serialVersionUID = 1L;
    private Acceptor acceptor = null;
    private static FIXimulatorApplication application = null;
    private static InstrumentSet instruments = null;
    private static LogMessageSet messages = null;
    private FastMulticastPublisher fastPublisher;
    private SoupBinTcpServer itchServer;
    
    public FIXimulator() {
        this("config/FIXimulator.cfg");
    }

    public FIXimulator(String configurationPath) {
        instruments = new InstrumentSet(new File("config/instruments.xml"));
        messages = new LogMessageSet();
        try (InputStream inputStream = new BufferedInputStream(
                new FileInputStream(new File(configurationPath)))) {
            SessionSettings settings = new SessionSettings(inputStream);
            application = new FIXimulatorApplication( settings, messages );
            boolean matchingEnabled = settings.getBoolOrDefault(
                    "FIXimulatorMatchingEngine", false);
            boolean fastOutput = settings.getBoolOrDefault("FIXimulatorFastOutput", false);
            boolean itchOutput = settings.getBoolOrDefault("FIXimulatorITCHOutput", false);
            if ((fastOutput || itchOutput) && !matchingEnabled) {
                throw new IllegalArgumentException(
                        "ITCH and FAST output require FIXimulatorMatchingEngine=Y");
            }
            if (fastOutput) {
                fastPublisher = new FastMulticastPublisher(
                        application.getMatchingEngine(),
                        Path.of(settings.getString("FIXimulatorFastTemplate")),
                        settings.getString("FIXimulatorFastMulticastAddress"),
                        settings.getInt("FIXimulatorFastMulticastPort"),
                        settings.getInt("FIXimulatorFastDepth"));
                application.getMatchingEngine().addListener(fastPublisher);
            }
            if (itchOutput) {
                itchServer = new SoupBinTcpServer(
                        settings.getStringOrDefault("FIXimulatorITCHHost", "127.0.0.1"),
                        settings.getIntOrDefault("FIXimulatorITCHPort", 9010),
                        settings.getStringOrDefault("FIXimulatorITCHUsername", "QAUSER"),
                        settings.getStringOrDefault("FIXimulatorITCHPassword", "QAPASSWORD"),
                        settings.getStringOrDefault("FIXimulatorITCHSession", "FIXIMULATOR"));
                application.getMatchingEngine().addListener(
                        new ItchMarketDataPublisher(new Itch50Encoder(), itchServer));
            }
            MessageStoreFactory messageStoreFactory = 
                    new FileStoreFactory( settings );
            boolean logToFile = false;
            boolean logToDB = false;
            LogFactory logFactory;
            try {
                logToFile = settings.getBool("FIXimulatorLogToFile");
                logToDB = settings.getBool("FIXimulatorLogToDB");
            } catch (FieldConvertError ex) {}
            if ( logToFile && logToDB ) {
                logFactory = new CompositeLogFactory(
                    new LogFactory[] { new ScreenLogFactory(settings), 
                                       new FileLogFactory(settings),
                                       new JdbcLogFactory(settings)});
            } else if ( logToFile ) {
                logFactory = new CompositeLogFactory(
                    new LogFactory[] { new ScreenLogFactory(settings), 
                                       new FileLogFactory(settings)});
            } else if ( logToDB ) {
                logFactory = new CompositeLogFactory(
                    new LogFactory[] { new ScreenLogFactory(settings), 
                                       new JdbcLogFactory(settings)});
            } else {
                logFactory = new ScreenLogFactory(settings);
            }
            MessageFactory messageFactory = new DefaultMessageFactory();
            acceptor = new SocketAcceptor
                    ( application, messageStoreFactory, 
                            settings, logFactory, messageFactory );
        } catch (IOException | ConfigError | FieldConvertError exception) {
            closeOutputServices();
            throw new IllegalStateException(
                    "Unable to initialize FIXimulator from " + configurationPath,
                    exception);
        } catch (RuntimeException exception) {
            closeOutputServices();
            throw exception;
        }
    }

    public static InstrumentSet getInstruments() {
        return instruments;
    }
    
    public static FIXimulatorApplication getApplication() {
        return application;
    }
	
    public static LogMessageSet getMessageSet() {
        return messages;
    }
    
    public void start() {
        try {
            if (itchServer != null) {
                itchServer.start();
            }
            acceptor.start();
        } catch (Exception exception) {
            closeOutputServices();
            throw new IllegalStateException("Unable to start FIXimulator acceptor", exception);
        }
    }

    public void stop() {
        try {
            if (acceptor != null) {
                acceptor.stop();
            }
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to stop FIXimulator acceptor", exception);
        } finally {
            closeOutputServices();
        }
    }

    private void closeOutputServices() {
        if (itchServer != null) {
            itchServer.close();
            itchServer = null;
        }
        if (fastPublisher != null) {
            fastPublisher.close();
            fastPublisher = null;
        }
    }
}

