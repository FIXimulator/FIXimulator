/*
 * File     : FIXimulatorApplication.java
 *
 * Author   : Zoltan Feledy
 * 
 * Contents : This is the application class that contains all the 
 *             logic for message handling.            
 * 
 */

package edu.harvard.fas.zfeledy.fiximulator.core;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Date;
import java.util.Random;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.math.BigDecimal;

import javax.swing.JLabel;
import quickfix.Application;
import quickfix.DataDictionary;
import quickfix.DoNotSend;
import quickfix.FieldNotFound;
import quickfix.IncorrectDataFormat;
import quickfix.IncorrectTagValue;
import quickfix.Message;
import quickfix.MessageCracker;
import quickfix.RejectLogon;
import quickfix.Session;
import quickfix.SessionID;
import quickfix.SessionNotFound;
import quickfix.SessionSettings;
import quickfix.UnsupportedMessageType;
import quickfix.field.AvgPx;
import quickfix.field.ClOrdID;
import quickfix.field.CumQty;
import quickfix.field.Currency;
import quickfix.field.CxlRejResponseTo;
import quickfix.field.ExecID;
import quickfix.field.ExecRefID;
import quickfix.field.ExecTransType;
import quickfix.field.ExecType;
import quickfix.field.IDSource;
import quickfix.field.IOINaturalFlag;
import quickfix.field.IOIRefID;
import quickfix.field.IOIShares;
import quickfix.field.IOITransType;
import quickfix.field.IOIID;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEngine;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEvent;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder;
import quickfix.field.LastPx;
import quickfix.field.LastShares;
import quickfix.field.LeavesQty;
import quickfix.field.OnBehalfOfCompID;
import quickfix.field.OnBehalfOfSubID;
import quickfix.field.OrdStatus;
import quickfix.field.OrderID;
import quickfix.field.OrderQty;
import quickfix.field.OrigClOrdID;
import quickfix.field.Price;
import quickfix.field.SecurityDesc;
import quickfix.field.SecurityID;
import quickfix.field.Side;
import quickfix.field.Symbol;
import quickfix.field.ValidUntilTime;
import quickfix.fix42.Message.Header;

public class FIXimulatorApplication extends MessageCracker 
                                    implements Application {
    private boolean connected;
    private JLabel connectedStatus;
    private JLabel ioiSenderStatus;
    private JLabel executorStatus;
    private boolean ioiSenderStarted;
    private boolean executorStarted;
    private IOIsender ioiSender;
    private Thread ioiSenderThread;
    private Executor executor;
    private Thread executorThread;
    private LogMessageSet messages;
    private SessionSettings settings;
    private SessionID currentSession;
    private Random random = new Random();
    private IOIset iois = null;
    private OrderSet orders = null;
    private ExecutionSet executions = null;
    private final MatchingEngine matchingEngine = new MatchingEngine();
    private final boolean matchingEngineEnabled;
    
    public FIXimulatorApplication( SessionSettings settings, 
            LogMessageSet messages ){
            this.settings = settings;
            this.messages = messages;
            iois = new IOIset();
            orders = new OrderSet();
            executions = new ExecutionSet();
            boolean matchingEnabled = false;
            try {
                matchingEnabled = settings.getBool("FIXimulatorMatchingEngine");
            } catch (Exception ex) {
                // Preserve manual/automatic simulated fills when no matching setting exists.
            }
            matchingEngineEnabled = matchingEnabled;
    }
	
    public void onCreate( SessionID sessionID ) {}
	
    public void onLogon( SessionID sessionID ) {
        connected = true;
        currentSession = sessionID;
        getApplicationDictionary(sessionID);
        if (connectedStatus != null)
            connectedStatus.setIcon(new javax.swing.ImageIcon(getClass()
            .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/green.gif")));
    }

    public void onLogout( SessionID sessionID ) {
    	connected = false;
    	currentSession = null;
        if (connectedStatus != null) {
            connectedStatus.setIcon(new javax.swing.ImageIcon(getClass()
                    .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/red.gif")));
        }
    }
	
    // IndicationofInterest handling
    public void onMessage( quickfix.fix42.IndicationofInterest message, 
            SessionID sessionID )
    	throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {}
	
    // NewOrderSingle handling
    public void onMessage( quickfix.fix42.NewOrderSingle message, 
            SessionID sessionID )
    	throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleNewOrder(new Order(message));
    }

    public void onMessage( quickfix.fix50sp1.NewOrderSingle message,
            SessionID sessionID )
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleNewOrder(Order.fromNewOrder(message));
    }

    public void onMessage( quickfix.fix50sp2.NewOrderSingle message,
            SessionID sessionID )
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleNewOrder(Order.fromNewOrder(message));
    }

    private void handleNewOrder(Order order) {
        order.setReceivedOrder( true );
        if (matchingEngineEnabled) {
            orders.add(order, false);
            submitToMatchingEngine(order);
            return;
        }
        if ( executorStarted ) {
            orders.add( order, true );
            executorThread.interrupt();
        } else {
            orders.add( order, false );
            boolean autoAck = false;
            try {
                autoAck = settings.getBool("FIXimulatorAutoAcknowledge");
            } catch ( Exception e ) {}
            if ( autoAck ) {
                acknowledge( order );
            }
        }
    }

    // OrderCancelRequest handling
    public void onMessage( quickfix.fix42.OrderCancelRequest message, 
            SessionID sessionID )
    	throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleCancelRequest(new Order(message));
    }

    public void onMessage( quickfix.fix50sp1.OrderCancelRequest message,
            SessionID sessionID )
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleCancelRequest(Order.fromCancelRequest(message));
    }

    public void onMessage( quickfix.fix50sp2.OrderCancelRequest message,
            SessionID sessionID )
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleCancelRequest(Order.fromCancelRequest(message));
    }

    private void handleCancelRequest(Order order) {
        order.setReceivedCancel( true );
        orders.add( order, false );
        if (matchingEngineEnabled) {
            applyMatchingEvents(matchingEngine.cancel(
                    order.getOrigClientID(), order.getClientID()));
            return;
        }
        boolean autoPending = false;
        boolean autoCancel = false;
        try {
            autoPending = settings.getBool("FIXimulatorAutoPendingCancel");
            autoCancel = settings.getBool("FIXimulatorAutoCancel");
        } catch ( Exception e ) {}
        if ( autoPending ) {
            pendingCancel(order);
        }
        if ( autoCancel ) {
            cancel(order);
        }
    }

    // OrderReplaceRequest handling
    public void onMessage( quickfix.fix42.OrderCancelReplaceRequest message, 
            SessionID sessionID )
    	throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleReplaceRequest(new Order(message));
    }

    public void onMessage( quickfix.fix50sp1.OrderCancelReplaceRequest message,
            SessionID sessionID )
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleReplaceRequest(Order.fromReplaceRequest(message));
    }

    public void onMessage( quickfix.fix50sp2.OrderCancelReplaceRequest message,
            SessionID sessionID )
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleReplaceRequest(Order.fromReplaceRequest(message));
    }

    private void handleReplaceRequest(Order order) {
        order.setReceivedReplace( true );
        orders.add( order, false );
        if (matchingEngineEnabled) {
            MatchingOrder replacement = toMatchingOrder(order);
            if (replacement == null) {
                order.setReceivedReplace(false);
                reject(order);
            } else {
                applyMatchingEvents(matchingEngine.replace(
                        order.getOrigClientID(), replacement));
            }
            return;
        }
        boolean autoPending = false;
        boolean autoCancel = false;
        try {
            autoPending = settings.getBool("FIXimulatorAutoPendingReplace");
            autoCancel = settings.getBool("FIXimulatorAutoReplace");
        } catch ( Exception e ) {}
        if ( autoPending ) {
            pendingReplace(order);
        }
        if ( autoCancel ) {
            replace(order);
        }
    }

    public void onMessage(quickfix.fix42.OrderStatusRequest message,
            SessionID sessionID)
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleOrderStatusRequest(message);
    }

    public void onMessage(quickfix.fix50sp1.OrderStatusRequest message,
            SessionID sessionID)
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleOrderStatusRequest(message);
    }

    public void onMessage(quickfix.fix50sp2.OrderStatusRequest message,
            SessionID sessionID)
            throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {
        handleOrderStatusRequest(message);
    }

    private void handleOrderStatusRequest(Message request) throws FieldNotFound {
        Order order = null;
        if (request.isSetField(ClOrdID.FIELD)) {
            order = orders.getOrder(request.getString(ClOrdID.FIELD));
        }
        if (order == null && request.isSetField(OrderID.FIELD)) {
            order = orders.getOrder(request.getString(OrderID.FIELD));
        }
        if (order == null) {
            Message reject = new Message();
            reject.getHeader().setString(quickfix.field.MsgType.FIELD, "j");
            reject.setString(quickfix.field.RefMsgType.FIELD, "H");
            reject.setInt(quickfix.field.BusinessRejectReason.FIELD, 0);
            reject.setString(quickfix.field.Text.FIELD,
                    "OrderStatusRequest did not identify a known order");
            sendMessage(reject);
            return;
        }

        Execution status = new Execution(order);
        status.setExecType(ExecType.ORDER_STATUS);
        status.setExecTranType(ExecTransType.STATUS);
        status.setLeavesQty(order.getOpen());
        status.setCumQty(order.getExecuted());
        status.setAvgPx(order.getAvgPx());
        sendExecution(status);
    }

    // OrderCancelReject handling
    public void onMessage( quickfix.fix42.OrderCancelReject message, 
            SessionID sessionID )
    	throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {}
    
    // ExecutionReport handling
    public void onMessage( quickfix.fix42.ExecutionReport message, 
            SessionID sessionID )
    	throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {}
    
    public void onMessage( quickfix.fix42.DontKnowTrade message,
            SessionID sessionID )
    	throws FieldNotFound, UnsupportedMessageType, IncorrectTagValue {

        try {
            ExecID execID = new ExecID();
            message.get(execID);
            Execution execution = 
                    executions.getExecution(execID.getValue().toString());
            execution.setDKd(true);
            executions.update();
        } catch (FieldNotFound ex) {}
    }

    public void fromApp( Message message, SessionID sessionID ) 
        throws FieldNotFound, IncorrectDataFormat, 
            IncorrectTagValue, UnsupportedMessageType {
        messages.add(message, true, getApplicationDictionary(sessionID), sessionID);
        crack(message, sessionID);
    }

    public void toApp( Message message, SessionID sessionID ) throws DoNotSend {
        try {
            messages.add(message, false, getApplicationDictionary(sessionID), sessionID);
        } catch (Exception e) {	e.printStackTrace(); }
    }

    private DataDictionary getApplicationDictionary(SessionID sessionID) {
        Session session = Session.lookupSession(sessionID);
        if (sessionID.getBeginString().equals("FIXT.1.1")) {
            return session.getDataDictionaryProvider()
                    .getApplicationDataDictionary(session.getTargetDefaultApplicationVersionID());
        }
        return session.getDataDictionary();
    }
    
    public void fromAdmin( Message message, SessionID sessionID ) 
    	throws 
        FieldNotFound, IncorrectDataFormat, IncorrectTagValue, RejectLogon {}
	
    public void toAdmin( Message message, SessionID sessionID ) {}
    
    public void addStatusCallbacks ( JLabel connectedStatus, 
            JLabel ioiSenderStatus, JLabel executorStatus ) {
        this.connectedStatus = connectedStatus;
        this.ioiSenderStatus = ioiSenderStatus;
        this.executorStatus = executorStatus;
    }
    
    public boolean getConnectionStatus(){
        return connected;
    }
    
    public IOIset getIOIs() {
        return iois;
    }
    
    public OrderSet getOrders() {
        return orders;
    }
    
    public ExecutionSet getExecutions() {
        return executions;
    }
    
    public SessionSettings getSettings() {
        return settings;
    }

    public MatchingEngine getMatchingEngine() {
        return matchingEngine;
    }

    private void submitToMatchingEngine(Order order) {
        MatchingOrder matchingOrder = toMatchingOrder(order);
        if (matchingOrder == null) {
            reject(order);
            return;
        }
        applyMatchingEvents(matchingEngine.submit(matchingOrder));
    }

    private MatchingOrder toMatchingOrder(Order order) {
        MatchingOrder.Side side;
        if (order.getFIXSide() == Side.BUY) {
            side = MatchingOrder.Side.BUY;
        } else if (order.getFIXSide() == Side.SELL) {
            side = MatchingOrder.Side.SELL;
        } else {
            return null;
        }

        MatchingOrder.Type type;
        if (order.getFIXType() == quickfix.field.OrdType.MARKET) {
            type = MatchingOrder.Type.MARKET;
        } else if (order.getFIXType() == quickfix.field.OrdType.LIMIT) {
            type = MatchingOrder.Type.LIMIT;
        } else {
            return null;
        }

        MatchingOrder.TimeInForce timeInForce;
        switch (order.getFIXTif()) {
            case '0':
                timeInForce = MatchingOrder.TimeInForce.DAY;
                break;
            case '1':
                timeInForce = MatchingOrder.TimeInForce.GOOD_TILL_CANCEL;
                break;
            case '3':
                timeInForce = MatchingOrder.TimeInForce.IMMEDIATE_OR_CANCEL;
                break;
            case '4':
                timeInForce = MatchingOrder.TimeInForce.FILL_OR_KILL;
                break;
            default:
                return null;
        }

        try {
            return new MatchingOrder(order.getClientID(), order.getSymbol(), side, type,
                    timeInForce, BigDecimal.valueOf(order.getQuantity()),
                    type == MatchingOrder.Type.LIMIT
                            ? BigDecimal.valueOf(order.getLimit()) : null);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private void applyMatchingEvents(java.util.List<MatchingEvent> events) {
        for (MatchingEvent event : events) {
            Order order = orders.getOrder(event.clientOrderId());
            if (order == null) {
                throw new IllegalStateException(
                        "Matching event references an order not in the order collection: "
                                + event.clientOrderId());
            }
            switch (event.type()) {
                case ACCEPTED:
                    acknowledge(order);
                    break;
                case RESTING:
                    break;
                case REJECTED:
                    if (event.relatedOrderId() == null) {
                        reject(order);
                    } else {
                        rejectCancelReplace(order, order.isReceivedCancel());
                    }
                    break;
                case TRADE:
                    Execution execution = new Execution(order);
                    execution.setLastShares(event.quantity().doubleValue());
                    execution.setLastPx(event.price().doubleValue());
                    execute(execution);
                    break;
                case CANCELLED: {
                    Order cancelledOrder = orders.getOrder(event.relatedOrderId());
                    if (cancelledOrder != null) {
                        cancelledOrder.setStatus(OrdStatus.CANCELED);
                        cancelledOrder.setOpen(0);
                    }
                    cancel(order);
                    break;
                }
                case REPLACED: {
                    Order replacedOrder = orders.getOrder(event.relatedOrderId());
                    if (replacedOrder != null) {
                        replacedOrder.setStatus(OrdStatus.REPLACED);
                        replacedOrder.setOpen(0);
                    }
                    order.setOpen(event.leavesQuantity().doubleValue());
                    replace(order);
                    break;
                }
                case EXPIRED:
                    expire(order, event.leavesQuantity().doubleValue());
                    break;
                default:
                    throw new IllegalStateException("Unsupported matching event: " + event.type());
            }
        }
    }

    private void expire(Order order, double leavesQuantity) {
        order.setStatus(OrdStatus.EXPIRED);
        order.setOpen(leavesQuantity);
        order.setReceivedOrder(false);
        order.setReceivedCancel(false);
        order.setReceivedReplace(false);
        Execution expired = new Execution(order);
        expired.setExecType(ExecType.EXPIRED);
        expired.setExecTranType(ExecTransType.NEW);
        expired.setLeavesQty(leavesQuantity);
        expired.setCumQty(order.getExecuted());
        expired.setAvgPx(order.getAvgPx());
        sendExecution(expired);
        orders.update();
    }
    
    public void saveSettings() {
        try {
            OutputStream outputStream = 
                    new BufferedOutputStream(
                    new FileOutputStream(
                    new File("config/FIXimulator.cfg")));
            settings.toStream(outputStream);
        } catch (FileNotFoundException ex) {
            ex.printStackTrace();
        }
    }
    
    // Message handling methods
    public void acknowledge( Order order ) {
        Execution acknowledgement = new Execution(order);
        order.setStatus(OrdStatus.NEW);
        acknowledgement.setExecType(ExecType.NEW);
        acknowledgement.setExecTranType(ExecTransType.NEW);
        acknowledgement.setLeavesQty(order.getOpen());
        sendExecution(acknowledgement);
        order.setReceivedOrder(false);
        orders.update();
    }
    
    public void reject( Order order ) {
        Execution reject = new Execution(order);
        order.setStatus(OrdStatus.REJECTED);
        reject.setExecType(ExecType.REJECTED);
        reject.setExecTranType(ExecTransType.NEW);
        reject.setLeavesQty(order.getOpen());
        sendExecution(reject);
        order.setReceivedOrder(false);
        orders.update();
    }
    
    public void dfd( Order order ) {
        Execution dfd = new Execution(order);
        order.setStatus(OrdStatus.DONE_FOR_DAY);
        dfd.setExecType(ExecType.DONE_FOR_DAY);
        dfd.setExecTranType(ExecTransType.NEW);
        dfd.setLeavesQty(order.getOpen());
        dfd.setCumQty(order.getExecuted());
        dfd.setAvgPx(order.getAvgPx());
        sendExecution(dfd);
        orders.update();
    }

    public void pendingCancel( Order order ) {
        Execution pending = new Execution(order);
        order.setStatus(OrdStatus.PENDING_CANCEL);
        pending.setExecType(ExecType.PENDING_CANCEL);
        pending.setExecTranType(ExecTransType.NEW);
        pending.setLeavesQty(order.getOpen());
        pending.setCumQty(order.getExecuted());
        pending.setAvgPx(order.getAvgPx());
        sendExecution(pending);
        order.setReceivedCancel(false);
        orders.update();
    }
        
    public void cancel( Order order ) {
        Execution cancel = new Execution(order);
        order.setStatus(OrdStatus.CANCELED);
        order.setOpen(0);
        cancel.setExecType(ExecType.CANCELED);
        cancel.setExecTranType(ExecTransType.NEW);
        cancel.setLeavesQty(order.getOpen());
        cancel.setCumQty(order.getExecuted());
        cancel.setAvgPx(order.getAvgPx());
        sendExecution(cancel);
        order.setReceivedCancel(false);
        orders.update();
    }

    public void rejectCancelReplace( Order order, boolean cancel ) {
        order.setReceivedCancel(false);
        order.setReceivedReplace(false);
        // *** Required fields ***
        // OrderID (37)
        OrderID orderID = new OrderID(order.getID());
        
        ClOrdID clientID = new ClOrdID(order.getClientID());
        
        OrigClOrdID origClientID = new OrigClOrdID(order.getOrigClientID());
        
        // OrdStatus (39) Status as a result of this report
        if ( order.getStatus().equals("<UNKNOWN>") ) 
            order.setStatus(OrdStatus.NEW);
        OrdStatus ordStatus = new OrdStatus(order.getFIXStatus());
        
        CxlRejResponseTo responseTo = new CxlRejResponseTo();
        if ( cancel ) {
            responseTo.setValue(CxlRejResponseTo.ORDER_CANCEL_REQUEST);
        } else {
            responseTo.setValue(CxlRejResponseTo.ORDER_CANCEL_REPLACE_REQUEST);
        }
        
        // Construct OrderCancelReject message from required fields
        quickfix.fix42.OrderCancelReject rejectMessage =
                 new quickfix.fix42.OrderCancelReject(
                    orderID, 
                    clientID, 
                    origClientID, 
                    ordStatus, 
                    responseTo);
        
        // *** Send message ***
        sendMessage(rejectMessage);
        orders.update();
    }
        
    public void pendingReplace( Order order ) {
        Execution pending = new Execution(order);
        order.setStatus(OrdStatus.PENDING_REPLACE);
        pending.setExecType(ExecType.PENDING_REPLACE);
        pending.setExecTranType(ExecTransType.NEW);
        pending.setLeavesQty(order.getOpen());
        pending.setCumQty(order.getExecuted());
        pending.setAvgPx(order.getAvgPx());
        order.setReceivedReplace(false);
        sendExecution(pending);
        orders.update();
    }

    public void replace( Order order ) {
        Execution replace = new Execution(order);
        order.setStatus(OrdStatus.REPLACED);
        replace.setExecType(ExecType.REPLACED);
        replace.setExecTranType(ExecTransType.NEW);
        replace.setLeavesQty(order.getOpen());
        replace.setCumQty(order.getExecuted());
        replace.setAvgPx(order.getAvgPx());
        order.setReceivedReplace(false);
        sendExecution(replace);
        orders.update();
    }
    
    public void execute( Execution execution ){
        Order order = execution.getOrder();
        double fillQty = execution.getLastShares();
        double fillPrice = execution.getLastPx();
        double open = order.getOpen();
        // partial fill
        if ( fillQty < open ) {
            order.setOpen( open - fillQty );
            order.setStatus(OrdStatus.PARTIALLY_FILLED);
            execution.setExecType(ExecType.PARTIAL_FILL);  
            // full or over execution
        } else {
            order.setOpen(0);
            order.setStatus(OrdStatus.FILLED);
            execution.setExecType(ExecType.FILL);
        }
        double avgPx =(order.getAvgPx() * order.getExecuted()
                     + fillPrice * fillQty)
                     /(order.getExecuted() + fillQty );
        order.setAvgPx(avgPx);
        order.setExecuted(order.getExecuted() + fillQty);
        orders.update();
        // update execution
        execution.setExecTranType(ExecTransType.NEW);
        execution.setLeavesQty(order.getOpen());
        execution.setCumQty(order.getExecuted());
        execution.setAvgPx(avgPx);
        sendExecution(execution);
    }
    
    public void bust( Execution execution ){
        Execution bust = execution.clone();
        Order order = execution.getOrder();
        double fillQty = execution.getLastShares();
        double fillPrice = execution.getLastPx();
        double executed = order.getExecuted();
        // partial fill
        if ( fillQty < executed ) {
            order.setOpen( executed - fillQty );
            order.setStatus(OrdStatus.PARTIALLY_FILLED);
            double avgPx =(order.getAvgPx() * executed
                         - fillPrice * fillQty)
                         /(order.getExecuted() - fillQty );
            order.setAvgPx(avgPx);
            order.setExecuted(order.getExecuted() - fillQty);
            // full or over execution
        } else {
            order.setOpen(order.getQuantity());
            order.setStatus(OrdStatus.NEW);
            order.setAvgPx(0);
            order.setExecuted(0);
        }
        orders.update();
        // update execution
        bust.setExecTranType(ExecTransType.CANCEL);
        bust.setLeavesQty(order.getOpen());
        bust.setCumQty(order.getExecuted());
        bust.setAvgPx(order.getAvgPx());
        sendExecution(bust);
    }

    public void correct( Execution correction ){
        Order order = correction.getOrder();
        Execution original = executions.getExecution(correction.getRefID());
        
        double fillQty = correction.getLastShares();
        double oldQty = original.getLastShares();
        
        double fillPrice = correction.getLastPx();
        double oldPrice = original.getLastPx();
        
        double executed = order.getExecuted();
        double ordered = order.getQuantity();
        
        double newCumQty = executed - oldQty + fillQty;
        double avgPx =(order.getAvgPx() * executed
                     - oldPrice * oldQty
                     + fillPrice * fillQty)
                     / newCumQty;        
        
        // partial fill
        if ( newCumQty < ordered ) {
            order.setOpen( ordered - newCumQty );
            order.setStatus(OrdStatus.PARTIALLY_FILLED);
        // full or over execution
        } else {
            order.setOpen(0);
            order.setStatus(OrdStatus.FILLED);
        }
        
        order.setAvgPx(avgPx);
        order.setExecuted(newCumQty);
        orders.update();
        
        // update execution
        correction.setExecTranType(ExecTransType.CORRECT);
        correction.setLeavesQty(order.getOpen());
        correction.setCumQty(order.getExecuted());
        correction.setAvgPx(order.getAvgPx());
        sendExecution(correction);
    }

    // Message sending methods
    public void sendMessage( Message message ) {
        String oboCompID = "<UNKNOWN>";
        String oboSubID = "<UNKNOWN>";
        boolean sendoboCompID = false;
        boolean sendoboSubID = false;
        
        try {
            oboCompID = settings.getString(currentSession, "OnBehalfOfCompID");
            oboSubID = settings.getString(currentSession, "OnBehalfOfSubID");
            sendoboCompID = settings.getBool("FIXimulatorSendOnBehalfOfCompID");
            sendoboSubID = settings.getBool("FIXimulatorSendOnBehalfOfSubID");
        } catch ( Exception e ) {}
        
        // Add OnBehalfOfCompID
        if ( sendoboCompID && !oboCompID.equals("") ) {
            OnBehalfOfCompID onBehalfOfCompID = new OnBehalfOfCompID(oboCompID);
            quickfix.FieldMap header = message.getHeader();
            header.setString(OnBehalfOfCompID.FIELD, onBehalfOfCompID.getValue());
        }

        // Add OnBehalfOfSubID
        if ( sendoboSubID && !oboSubID.equals("") ) {
            OnBehalfOfSubID onBehalfOfSubID = new OnBehalfOfSubID(oboSubID);
            quickfix.FieldMap header = message.getHeader();
            header.setString(OnBehalfOfSubID.FIELD, onBehalfOfSubID.getValue());
        }
        
        // Send actual message
        try {
            Session.sendToTarget( message, currentSession );
        } catch ( SessionNotFound e ) { e.printStackTrace(); }
    }
    
    public void sendIOI( IOI ioi ) {
        // *** Required fields ***
        // IOIid
        IOIID ioiID = new IOIID( ioi.getID() );

        // IOITransType
        IOITransType ioiType = null;
        if ( ioi.getType().equals("NEW") )
            ioiType = new IOITransType( IOITransType.NEW );
        if ( ioi.getType().equals("CANCEL") )
            ioiType = new IOITransType( IOITransType.CANCEL );
        if ( ioi.getType().equals("REPLACE") )
            ioiType = new IOITransType( IOITransType.REPLACE );
        
        // Side
        Side side = null;
        if ( ioi.getSide().equals("BUY") ) side = new Side( Side.BUY );
        if ( ioi.getSide().equals("SELL") ) side = new Side( Side.SELL );
        if ( ioi.getSide().equals("UNDISCLOSED") )
            side = new Side( Side.UNDISCLOSED );

        // IOIShares
        IOIShares shares = new IOIShares( ioi.getQuantity().toString() );

        // Symbol
        Symbol symbol = new Symbol( ioi.getSymbol() );

        // Construct IOI from required fields
        quickfix.fix42.IndicationofInterest fixIOI = 
            new quickfix.fix42.IndicationofInterest(
            ioiID, ioiType, symbol, side, shares);

        // *** Conditionally required fields ***
        // IOIRefID
        IOIRefID ioiRefID = null;
        if ( ioi.getType().equals("CANCEL") || ioi.getType().equals("REPLACE")){
            ioiRefID = new IOIRefID( ioi.getRefID() );
            fixIOI.set(ioiRefID);
        }
        
        // *** Optional fields ***
        // SecurityID
        SecurityID securityID = new SecurityID( ioi.getSecurityID() );
        fixIOI.set( securityID );

        // IDSource
        IDSource idSource = null;
        if (ioi.getIDSource().equals("TICKER"))
            idSource = new IDSource( IDSource.EXCHANGE_SYMBOL );
        if (ioi.getIDSource().equals("RIC"))
            idSource = new IDSource( IDSource.RIC_CODE );
        if (ioi.getIDSource().equals("SEDOL"))
            idSource = new IDSource( IDSource.SEDOL );
        if (ioi.getIDSource().equals("CUSIP"))
            idSource = new IDSource( IDSource.CUSIP );
        if (ioi.getIDSource().equals("UNKOWN"))
            idSource = new IDSource( "100" );
        fixIOI.set( idSource );

        // Price
        Price price = new Price( ioi.getPrice() );
        fixIOI.set( price );

        // IOINaturalFlag
        IOINaturalFlag ioiNaturalFlag = new IOINaturalFlag();
        if ( ioi.getNatural().equals("YES") ) 
            ioiNaturalFlag.setValue( true );
        if ( ioi.getNatural().equals("NO") ) 
            ioiNaturalFlag.setValue( false );
        fixIOI.set( ioiNaturalFlag );

        // SecurityDesc
        Instrument instrument = 
                FIXimulator.getInstruments().getInstrument(ioi.getSymbol());
        String name = "Unknown security";
        if ( instrument != null ) name = instrument.getName();
        SecurityDesc desc = new SecurityDesc( name );
        fixIOI.set( desc );

        // ValidUntilTime
        int minutes = 30;
        long expiry = new Date().getTime() + 1000 * 60 * minutes;
        Date validUntil = new Date( expiry );
        ValidUntilTime validTime = new ValidUntilTime(
                LocalDateTime.ofInstant(validUntil.toInstant(), ZoneOffset.UTC));
        fixIOI.set( validTime );

        //Currency
        Currency currency = new Currency( "USD" );
        fixIOI.set( currency );

        // *** Send message ***
        sendMessage(fixIOI);
        iois.add(ioi);
    }
    
    public void sendExecution( Execution execution ) {
        Order order = execution.getOrder();
        if (currentSession != null
                && "FIXT.1.1".equals(currentSession.getBeginString())) {
            sendFix50Execution(execution, order);
            return;
        }
        
        // *** Required fields ***
        // OrderID (37)
        OrderID orderID = new OrderID(order.getID()); 
        
        // ExecID (17)
        ExecID execID = new ExecID(execution.getID());
        
        // ExecTransType (20)
        ExecTransType execTransType = 
                new ExecTransType(execution.getFIXExecTranType());

        // ExecType (150) Status of this report
        ExecType execType = new ExecType(execution.getFIXExecType());
            
        // OrdStatus (39) Status as a result of this report
        OrdStatus ordStatus = 
                new OrdStatus(execution.getOrder().getFIXStatus());

        // Symbol (55)
        Symbol symbol = new Symbol(execution.getOrder().getSymbol());
        
        //  Side (54)
        Side side = new Side(execution.getOrder().getFIXSide());
        
        // LeavesQty ()
        LeavesQty leavesQty = new LeavesQty(execution.getLeavesQty());
        
        // CumQty ()
        CumQty cumQty = new CumQty(execution.getCumQty());
        
        // AvgPx ()
        AvgPx avgPx = new AvgPx(execution.getAvgPx());
        
        // Construct Execution Report from required fields
        quickfix.fix42.ExecutionReport executionReport = 
                new quickfix.fix42.ExecutionReport(
                    orderID, 
                    execID, 
                    execTransType, 
                    execType, 
                    ordStatus, 
                    symbol, 
                    side, 
                    leavesQty, 
                    cumQty, 
                    avgPx);
    
        // *** Conditional fields ***
        if(execution.getRefID() != null) {
            executionReport.set(
                    new ExecRefID(execution.getRefID()));
        }
        
        // *** Optional fields ***
        executionReport.set(new ClOrdID(execution.getOrder().getClientID()));
        executionReport.set(new OrderQty(execution.getOrder().getQuantity()));
        executionReport.set(new LastShares(execution.getLastShares()));
        executionReport.set(new LastPx(execution.getLastPx()));
        if( order.getSecurityID() != null 
            && order.getIdSource()!= null) {
            executionReport.set(new SecurityID(order.getSecurityID()));
            executionReport.set(new IDSource(order.getIdSource()));
        }
        
        // *** Send message ***
        sendMessage(executionReport);
        executions.add(execution);
    }

    private void sendFix50Execution(Execution execution, Order order) {
        Message report = new Message();
        report.getHeader().setString(quickfix.field.MsgType.FIELD, "8");
        report.setString(OrderID.FIELD, order.getID());
        report.setString(ExecID.FIELD, execution.getID());
        char execType = execution.getFIXExecType();
        if (execType == ExecType.PARTIAL_FILL || execType == ExecType.FILL) {
            execType = ExecType.TRADE;
        }
        report.setChar(ExecType.FIELD, execType);
        report.setChar(OrdStatus.FIELD, order.getFIXStatus());
        report.setChar(Side.FIELD, order.getFIXSide());
        report.setString(Symbol.FIELD, order.getSymbol());
        report.setString(LeavesQty.FIELD, Double.toString(execution.getLeavesQty()));
        report.setString(CumQty.FIELD, Double.toString(execution.getCumQty()));
        report.setString(AvgPx.FIELD, Double.toString(execution.getAvgPx()));
        report.setString(ClOrdID.FIELD, order.getClientID());
        report.setString(OrderQty.FIELD, Double.toString(order.getQuantity()));
        if (order.getOrigClientID() != null) {
            report.setString(OrigClOrdID.FIELD, order.getOrigClientID());
        }
        if (execution.getLastShares() > 0) {
            report.setString(LastShares.FIELD, Double.toString(execution.getLastShares()));
            report.setString(LastPx.FIELD, Double.toString(execution.getLastPx()));
        }
        if (order.getSecurityID() != null) {
            report.setString(SecurityID.FIELD, order.getSecurityID());
        }
        if (order.getIdSource() != null) {
            report.setString(IDSource.FIELD, order.getIdSource());
        }
        sendMessage(report);
        executions.add(execution);
    }
    
    // IOI Sender methods
    public void startIOIsender(Integer delay, String symbol, String securityID){
        try {
            ioiSender =  new IOIsender(delay, symbol, securityID);
            ioiSenderThread = new Thread(ioiSender);
            ioiSenderThread.start();
        } catch (Exception e) {e.printStackTrace();}
        if (connected && ioiSenderStarted)
            ioiSenderStatus.setIcon(new javax.swing.ImageIcon(getClass()
            .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/green.gif")));
    }    
    
    public void stopIOIsender(){
    	ioiSender.stopIOISender();
        ioiSenderThread.interrupt();
    	try {
            ioiSenderThread.join();
        } catch (InterruptedException e) {e.printStackTrace();}
        ioiSenderStatus.setIcon(new javax.swing.ImageIcon(getClass()
            .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/red.gif")));    
    }
     
    public void setNewDelay(Integer delay) { 		
        if (ioiSenderStarted) ioiSender.setDelay(delay);
    }     

    public void setNewSymbol( String identifier ) {
        if (ioiSenderStarted) ioiSender.setSymbol(identifier);
    }

    public void setNewSecurityID( String identifier ) {
        if (ioiSenderStarted) ioiSender.setSecurityID(identifier);
    }

    public class IOIsender implements Runnable {
    	InstrumentSet instruments;
    	private Integer delay;
    	private String symbolValue = "";
    	private String securityIDvalue = "";
    	
    	public IOIsender ( Integer delay, String symbol, String securityID ) {
            instruments = FIXimulator.getInstruments();
            ioiSenderStarted = true;
            this.delay = delay;
            symbolValue = symbol;
            securityIDvalue = securityID;
    	}
    	
    	public void stopIOISender() {
            ioiSenderStarted = false;	
        }

    	public void setDelay(Integer delay){
            this.delay = delay;
    	}
    	
     	public void setSymbol( String identifier ) {
            symbolValue = identifier;
     	}
     	
     	public void setSecurityID ( String identifier ) {
            securityIDvalue = identifier;
     	}
     	
        public void run() {
            while ( connected && ioiSenderStarted ) {
                sendRandomIOI();
                try {
                    Thread.sleep( delay.longValue() );
                } catch ( InterruptedException e ) {}
            }
            ioiSenderStatus.setIcon(new javax.swing.ImageIcon(getClass()
            .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/red.gif")));
        }
    	
    	public void sendRandomIOI() {
            Instrument instrument = instruments.randomInstrument();
            IOI ioi = new IOI();
            ioi.setType("NEW");
            
            // Side
            ioi.setSide("BUY");
            if ( random.nextBoolean() ) ioi.setSide("SELL");
            
            // IOIShares
            Integer quantity = new Integer( random.nextInt(1000) * 100 + 100 );
            ioi.setQuantity( quantity );

            // Symbol
            String value = "";
            if (symbolValue.equals( "Ticker" ) ) value = instrument.getTicker();
            if (symbolValue.equals( "RIC" ) ) value = instrument.getRIC();
            if (symbolValue.equals( "Sedol" ) ) value = instrument.getSedol();
            if (symbolValue.equals( "Cusip" ) ) value = instrument.getCusip();
            if ( value.equals( "" ) ) value = "<MISSING>";
            ioi.setSymbol( value );
            Symbol symbol = new Symbol( ioi.getSymbol() );
			
            // *** Optional fields ***
            // SecurityID
            value = "";
            if (securityIDvalue.equals("Ticker")) 
                value = instrument.getTicker();
            if (securityIDvalue.equals("RIC")) 
                value = instrument.getRIC();
            if (securityIDvalue.equals("Sedol"))
                value = instrument.getSedol();
            if (securityIDvalue.equals("Cusip"))
                value = instrument.getCusip();
            if ( value.equals( "" ) )
                value = "<MISSING>";
            ioi.setSecurityID( value );
            
            // IDSource
            if ( securityIDvalue.equals("Ticker") ) ioi.setIDSource("TICKER");
            if ( securityIDvalue.equals("RIC") ) ioi.setIDSource("RIC");
            if ( securityIDvalue.equals("Sedol") ) ioi.setIDSource("SEDOL");
            if ( securityIDvalue.equals("Cusip") ) ioi.setIDSource("CUSIP");
            if ( ioi.getSecurityID().equals("<MISSING>") ) 
                ioi.setIDSource("UNKNOWN");

            // Price
            int pricePrecision = 4;
            try {
                pricePrecision = 
                        (int)settings.getLong("FIXimulatorPricePrecision");
            } catch ( Exception e ) {}
            double factor = Math.pow( 10, pricePrecision );
            double price = Math.round( 
                    random.nextDouble() * 100 * factor ) / factor;
            ioi.setPrice(price);
            
            // IOINaturalFlag
            ioi.setNatural("No");
            if ( random.nextBoolean() ) ioi.setNatural("Yes");
            
            sendIOI(ioi);
        }
    }
    
    // Executor methods
    public void startExecutor( Integer delay, Integer partials ) {
        try {
            executor =  new Executor( delay, partials );
            executorThread = new Thread(executor);
            executorThread.start();
        } catch (Exception e) {e.printStackTrace();}
        if (connected && executorStarted)
            executorStatus.setIcon(new javax.swing.ImageIcon(getClass()
            .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/green.gif")));
    }

    public void stopExecutor(){
        executor.stopExecutor();
        executorThread.interrupt();
    	try {
            executorThread.join();
        } catch (InterruptedException e) {e.printStackTrace();}
        executorStatus.setIcon(new javax.swing.ImageIcon(getClass()
            .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/red.gif")));    
    }

    public void setNewExecutorDelay( Integer delay ) {
        if (executorStarted) executor.setDelay(delay);
    }
    
    public void setNewExecutorPartials( Integer partials ) {
        if (executorStarted) executor.setPartials(partials);
    }
    
    public class Executor implements Runnable {
    	InstrumentSet instruments;
    	private Integer delay;
    	private Integer partials;
        
        public Executor( Integer delay, Integer partials ) {
            instruments = FIXimulator.getInstruments();
            executorStarted = true;
            this.partials = partials;
            this.delay = delay;
        }
        
        public void run() {
            while ( connected && executorStarted ) {
                while ( orders.haveOrdersToFill() ) {
                    Order order = orders.getOrderToFill();
                    acknowledge(order);
                    fill(order);
                }
                // No orders to fill, check again in 5 seconds
                try {
                    Thread.sleep( 5000 );
                } catch ( InterruptedException e ) {}
            }
            executorStatus.setIcon(new javax.swing.ImageIcon(getClass()
            .getResource("/edu/harvard/fas/zfeledy/fiximulator/ui/red.gif")));            
        }
        
        public void stopExecutor(){
            executorStarted = false;           
        }
    	
        public void setDelay(Integer delay){
            this.delay = delay;
    	}
        
        public void setPartials(Integer partials){
            this.partials = partials;
        }
        
        public void fill( Order order ) {
            double fillQty = Math.floor( order.getQuantity() / partials );
            double fillPrice = 0.0;
            // try to look the price up from the instruments
            Instrument instrument = 
                    instruments.getInstrument(order.getSymbol());
            if (instrument != null){
                fillPrice = Double.valueOf(instrument.getPrice());
            // use a random price
            } else {
                int pricePrecision = 4;
                try {
                    pricePrecision = 
                            (int)settings.getLong("FIXimulatorPricePrecision");
                } catch ( Exception e ) {}
                double factor = Math.pow( 10, pricePrecision );
                fillPrice = Math.round( 
                    random.nextDouble() * 100 * factor ) / factor;                
            }
            
            if ( fillQty == 0 ) fillQty = 1;
            for (int i=0; i < partials; i++) {
                double open = order.getOpen();
                if ( open > 0 ) {
                    if ( fillQty < open && i != partials - 1) {
                        // send partial
                        // calculate fields
                        double priorQty = order.getExecuted();
                        double priorAvg = order.getAvgPx();
                        if (random.nextBoolean())
                            fillPrice += 0.01;
                        else
                            fillPrice -= 0.01;
                        double thisAvg = ((fillQty*fillPrice) 
                                + (priorQty*priorAvg))
                                / (priorQty + fillQty);
                        int pricePrecision = 4;
                        try {
                            pricePrecision = 
                            (int)settings.getLong("FIXimulatorPricePrecision");
                        } catch ( Exception e ) {}
                        double factor = Math.pow( 10, pricePrecision );
                        fillPrice = Math.round( fillPrice * factor ) / factor;
                        thisAvg = Math.round( thisAvg * factor ) / factor;                
                       // update order
                        order.setOpen( open - fillQty );
                        order.setStatus(OrdStatus.PARTIALLY_FILLED);
                        order.setExecuted(order.getExecuted() + fillQty);
                        order.setAvgPx(thisAvg);
                        orders.update();
                        // create execution
                        Execution partial = new Execution(order);
                        partial.setExecType(ExecType.PARTIAL_FILL);
                        partial.setExecTranType(ExecTransType.NEW);
                        partial.setLeavesQty(order.getOpen());
                        partial.setCumQty(order.getQuantity()-order.getOpen());
                        partial.setAvgPx(thisAvg);
                        partial.setLastShares(fillQty);
                        partial.setLastPx(fillPrice);
                        sendExecution(partial);
                    } else {
                        // send full
                        fillQty = open;
                        // calculate fields
                        double priorQty = order.getExecuted();
                        double priorAvg = order.getAvgPx();
                        if (random.nextBoolean())
                            fillPrice += 0.01;
                        else
                            fillPrice -= 0.01;
                        double thisAvg = ((fillQty*fillPrice) 
                                + (priorQty*priorAvg))
                                / (priorQty + fillQty);
                        int pricePrecision = 4;
                        try {
                            pricePrecision = 
                            (int)settings.getLong("FIXimulatorPricePrecision");
                        } catch ( Exception e ) {}
                        double factor = Math.pow( 10, pricePrecision );
                        fillPrice = Math.round( fillPrice * factor ) / factor;
                        thisAvg = Math.round( thisAvg * factor ) / factor;                
                        //update order
                        order.setOpen( open - fillQty );
                        order.setStatus(OrdStatus.FILLED);
                        order.setExecuted(order.getExecuted() + fillQty);
                        order.setAvgPx(thisAvg);
                        orders.update();
                        // create execution
                        Execution partial = new Execution(order);
                        partial.setExecType(ExecType.FILL);
                        partial.setExecTranType(ExecTransType.NEW);
                        partial.setLeavesQty(order.getOpen());
                        partial.setCumQty(order.getQuantity()-order.getOpen());
                        partial.setAvgPx(thisAvg);
                        partial.setLastShares(fillQty);
                        partial.setLastPx(fillPrice);
                        sendExecution(partial);
                        break;
                    }
                }
                try {
                    Thread.sleep( delay.longValue() );
                } catch ( InterruptedException e ) {}
            }
        }
    }
}
