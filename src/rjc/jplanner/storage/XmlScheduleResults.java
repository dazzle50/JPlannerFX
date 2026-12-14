/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.storage;

import java.io.IOException;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.schedule.AllocationStore;
import rjc.jplanner.plan.schedule.TaskResult;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskHierarchy;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.jplanner.storage.PlanLoadReport.SavedAttribute;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/******************** Reads and writes retained results for bounded scheduling *******************/
/*************************************************************************************************/

final class XmlScheduleResults
{
  private static final String      RESULTS_VERSION = "3";                                                                                                                                                                                              // calendar-backed
                                                                                                                                                                                                                                                       // allocation
                                                                                                                                                                                                                                                       // bounds
  private static final Pattern     RESULT_DECIMAL  = Pattern
      .compile( "([+-]?[0-9]+(?:\\.[0-9]+)?)(?:[eE][+-]?[0-9]+)?" );                                                                                                                                                                                   // stored
                                                                                                                                                                                                                                                       // quantities
                                                                                                                                                                                                                                                       // and
                                                                                                                                                                                                                                                       // credits
  private static final Set<String> HEADER_FIELDS   = Set.of( XmlLabels.XML_VERSION, XmlLabels.XML_OUTCOME,                                                                                                                                             // supported
                                                                                                                                                                                                                                                       // cache
                                                                                                                                                                                                                                                       // metadata
      XmlLabels.XML_OUT_OF_DATE, XmlLabels.XML_REASON, XmlLabels.XML_ALLOCATIONS_MEASURED );
  private static final Set<String> TASK_FIELDS     = Set.of( XmlLabels.XML_ID, XmlLabels.XML_START, XmlLabels.XML_END,                                                                                                                                 // supported
                                                                                                                                                                                                                                                       // task
                                                                                                                                                                                                                                                       // result
                                                                                                                                                                                                                                                       // fields
      XmlLabels.XML_ROUNDED_END, XmlLabels.XML_START_STATUS, XmlLabels.XML_END_STATUS, XmlLabels.XML_DURATION,
      XmlLabels.XML_DURATION_UNIT, XmlLabels.XML_WORK_MILLIS, XmlLabels.XML_WORK_DAYS, XmlLabels.XML_WARNINGS );

  // decoded values for an allocation waiting for its closing tag
  private record AllocationRow( int task, int resource, long start, long end, double quantity, double workMillis,
      double workDays )
  {
  }

  private final Plan                                   m_plan;                                   // detached plan whose input identities bind the results
  private final PlanLoadReport                         m_report;                                 // diagnostics for this load
  private final XmlResourceReader.Recovery             m_resourceRecovery;                       // repaired resource rows used by the cache
  private final TaskHierarchy                          m_hierarchy;                              // roles used to interpret saved result rows
  private final XmlTaskReader.Outline                  m_outline;                                // recovered task identities and affected ancestors
  private final SavedAttribute                         m_version;                                // position of the saved cache header
  private final SavedAttribute                         m_freshness;                              // saved freshness and its position
  private final ScheduleOutcome                        m_outcome;                                // saved outcome
  private final String                                 m_reason;                                 // saved reason for a partial result
  private final TaskResult[]                           m_results;                                // staged results by task row
  private final SavedAttribute[]                       m_resultIds;                              // locations of saved task result IDs
  private final LinkedHashMap<Integer, SavedAttribute> m_unassignedRows = new LinkedHashMap<>(); // first Unassigned row per task
  private AllocationStore.Builder                      m_allocations;                            // single builder for the complete allocation table
  private boolean                                      m_measured;                               // whether the allocation table can be kept
  private boolean                                      m_resultLost;                             // whether a saved task result was rejected
  private boolean                                      m_repairedResourceUsed;                   // whether a saved allocation used a repaired resource

  /***************************************** constructor *****************************************/
  private XmlScheduleResults( Plan plan, PlanLoadReport report, SavedAttribute version, SavedAttribute freshness,
      ScheduleOutcome outcome, String reason, XmlResourceReader.Recovery resourceRecovery,
      XmlTaskReader.Outline outline )
  {
    // stage the cache against its input identities without changing the plan
    m_plan = plan;
    m_report = report;
    m_resourceRecovery = resourceRecovery;
    m_outline = outline;
    m_hierarchy = plan.getTasks().buildHierarchy();
    m_resultLost = !outline.incompleteAncestors().isEmpty();
    m_version = version;
    m_freshness = freshness;
    m_outcome = outcome;
    m_reason = reason;
    m_results = new TaskResult[plan.getTasks().size()];
    m_resultIds = new SavedAttribute[m_results.length];
  }

  /******************************************** write ********************************************/
  static void write( Plan plan, XmlWriter xml, TaskHierarchy hierarchy, Map<Task, Integer> taskRows ) throws IOException
  {
    // write cached results independently of the current task inputs
    AllocationStore allocations = plan.getAllocations();
    if ( plan.getScheduleOutcome() == ScheduleOutcome.NONE )
    {
      if ( allocations.size() != 0 )
        throw new IOException( "Allocations require a retained scheduling result" );
      return;
    }

    xml.startElement( XmlLabels.XML_SCHEDULE_RESULTS );
    xml.attribute( XmlLabels.XML_VERSION, RESULTS_VERSION );
    xml.attribute( XmlLabels.XML_OUTCOME, plan.getScheduleOutcome().name() );
    boolean stale = plan.isScheduleOutOfDate();
    xml.attribute( XmlLabels.XML_OUT_OF_DATE, stale );
    optionalAttribute( xml, XmlLabels.XML_REASON, plan.getScheduleReason() );
    xml.attribute( XmlLabels.XML_ALLOCATIONS_MEASURED, plan.hasAllocationResults() );
    boolean complete = plan.getScheduleOutcome() == ScheduleOutcome.COMPLETE && !stale;
    boolean emptyProject = complete && plan.getTasks().getNotNullCount() == 0;
    for ( int row = 0; row < plan.getTasks().size(); row++ )
    {
      Task task = plan.getTask( row );
      if ( row != 0 && task.isBlank() )
        continue;

      var timing = task.getRetainedTiming();
      var values = task.getCalculatedValues();
      boolean summary = row == 0 || hierarchy.hasChildren( row );
      var result = new TaskResult( timing, values, task.getWarnings() );
      result.validateIntrinsic( row );
      if ( !stale )
        result.validateAgainstInputs( task, row, summary, complete, emptyProject );

      xml.startElement( XmlLabels.XML_TASK_RESULT );
      xml.attribute( XmlLabels.XML_ID, row );
      optionalAttribute( xml, XmlLabels.XML_START, timing.getStart() );
      optionalAttribute( xml, XmlLabels.XML_END, timing.getEnd() );
      optionalAttribute( xml, XmlLabels.XML_ROUNDED_END, timing.getRoundedEnd() );
      optionalAttribute( xml, XmlLabels.XML_START_STATUS, timing.getStartStatus() );
      optionalAttribute( xml, XmlLabels.XML_END_STATUS, timing.getEndStatus() );

      optionalAttribute( xml, XmlLabels.XML_DURATION, values.getDuration() );
      optionalAttribute( xml, XmlLabels.XML_DURATION_UNIT,
          values.getDurationUnit() == null ? null : values.getDurationUnit().name() );
      optionalAttribute( xml, XmlLabels.XML_WORK_MILLIS, values.getWorkMillis() );
      optionalAttribute( xml, XmlLabels.XML_WORK_DAYS, values.getWorkDays() );
      if ( !task.getWarnings().isEmpty() )
        xml.attribute( XmlLabels.XML_WARNINGS,
            String.join( " ", task.getWarnings().stream().sorted().map( TaskWarning::name ).toList() ) );
      xml.endElement();
    }
    if ( allocations.size() != 0 )
      writeAllocations( plan, xml, allocations, hierarchy, taskRows );
    xml.endElement();
  }

  /**************************************** writeAllocations **************************************/
  private static void writeAllocations( Plan plan, XmlWriter xml, AllocationStore allocations, TaskHierarchy hierarchy,
      Map<Task, Integer> taskRows ) throws IOException
  {
    // write the seven stored fields with participant identities mapped to the current file's ids
    var resourceIds = new IdentityHashMap<Resource, Integer>();
    if ( plan.getResources().isEmpty() || plan.getResource( 0 ) == null )
      throw new IOException( "Allocation results require the Unassigned resource" );
    // legacy files may leave row zero blank; the reserved slot still identifies Unassigned
    resourceIds.put( plan.getResource( 0 ), 0 );
    for ( int id = 1; id < plan.getResources().size(); id++ )
      if ( !plan.getResource( id ).isBlank() )
        resourceIds.put( plan.getResource( id ), id );

    for ( int row = 0; row < allocations.size(); row++ )
    {
      Integer task = taskRows.get( allocations.getTask( row ) );
      Integer resource = resourceIds.get( allocations.getResource( row ) );
      if ( task == null || task == 0 || resource == null )
        throw new IOException( "Allocation must refer to a live task and resource" );
      if ( hierarchy.hasChildren( task ) )
        throw new IOException( "Allocation cannot refer to summary task " + task );
      if ( ( resource == 0 ) != ( allocations.getResourceParticipantIndex( row ) == 0 ) )
        throw new IOException( "Allocation resource changed between named and Unassigned" );
      if ( resource == 0 && !plan.isScheduleOutOfDate()
          && allocations.getTask( row ).getValue( Task.FIELD.Resources.ordinal() ) != null )
        throw new IOException( "Unassigned capacity requires an unassigned task" );

      xml.startElement( XmlLabels.XML_ALLOCATION );
      xml.attribute( XmlLabels.XML_TASK_ID, task );
      xml.attribute( XmlLabels.XML_RESOURCE_ID, resource );
      xml.attribute( XmlLabels.XML_START_MILLIS, allocations.getStartMillis( row ) );
      xml.attribute( XmlLabels.XML_END_MILLIS, allocations.getEndMillis( row ) );
      xml.attribute( XmlLabels.XML_QUANTITY, plainDecimal( allocations.getQuantity( row ) ) );
      xml.attribute( XmlLabels.XML_WORK_MILLIS, plainDecimal( allocations.getWorkMillis( row ) ) );
      xml.attribute( XmlLabels.XML_WORK_DAYS, plainDecimal( allocations.getWorkDays( row ) ) );
      xml.endElement();
    }
  }

  /*************************************** optionalAttribute *************************************/
  private static void optionalAttribute( XmlWriter xml, String name, Object value ) throws IOException
  {
    // omit attributes for unavailable values
    if ( value != null )
      xml.attribute( name, value instanceof Double quantity ? plainDecimal( quantity ) : value );
  }

  /**************************************** plainDecimal *****************************************/
  private static String plainDecimal( double value )
  {
    // keep the round-trip digits and omit the redundant fractional part of whole numbers
    String text = Double.toString( value );
    int exponentIndex = text.indexOf( 'E' );
    if ( exponentIndex < 0 )
      return text.endsWith( ".0" ) ? text.substring( 0, text.length() - 2 ) : text;

    // expand scientific notation by moving the point without rounding any digits

    int start = text.charAt( 0 ) == '-' ? 1 : 0;
    int point = text.indexOf( '.' );
    int exponent = Integer.parseInt( text, exponentIndex + 1, text.length(), 10 );
    int shiftedPoint = point - start + exponent;
    String sign = text.substring( 0, start );
    String digits = text.substring( start, point ) + text.substring( point + 1, exponentIndex );

    if ( shiftedPoint <= 0 )
      return sign + "0." + "0".repeat( -shiftedPoint ) + digits;
    if ( shiftedPoint >= digits.length() )
      return sign + digits + "0".repeat( shiftedPoint - digits.length() );
    return sign + digits.substring( 0, shiftedPoint ) + "." + digits.substring( shiftedPoint );
  }

  /****************************************** readHeader *****************************************/
  static XmlScheduleResults readHeader( Plan plan, XMLStreamReader xml, PlanLoadReport report,
      XmlResourceReader.Recovery resourceRecovery, XmlTaskReader.Outline outline ) throws XMLStreamException
  {
    // validate the cache header before binding records to the plan's input rows
    var version = SavedAttribute.of( xml, attribute( xml, XmlLabels.XML_VERSION ) );
    if ( !RESULTS_VERSION.equals( version.value() ) )
    {
      discard( xml, report, XmlLabels.XML_VERSION, "Unsupported schedule results version" );
      return null;
    }
    if ( plan.getTasks().isEmpty() )
    {
      discard( xml, report, XmlLabels.XML_VERSION, "Schedule results must follow task data" );
      return null;
    }

    String outcomeText = attribute( xml, XmlLabels.XML_OUTCOME );
    String reason = attribute( xml, XmlLabels.XML_REASON );
    ScheduleOutcome outcome;
    if ( ScheduleOutcome.COMPLETE.name().equals( outcomeText ) && reason == null )
      outcome = ScheduleOutcome.COMPLETE;
    else if ( ScheduleOutcome.PARTIAL.name().equals( outcomeText ) && reason != null && !reason.isBlank() )
      outcome = ScheduleOutcome.PARTIAL;
    else
    {
      discard( xml, report, XmlLabels.XML_OUTCOME, "Invalid schedule outcome or partial reason: " + reason );
      return null;
    }

    var freshness = SavedAttribute.of( xml, attribute( xml, XmlLabels.XML_OUT_OF_DATE ) );
    if ( !isBoolean( freshness.value() ) )
    {
      discard( xml, report, XmlLabels.XML_OUT_OF_DATE, "Invalid schedule result freshness" );
      return null;
    }

    var results = new XmlScheduleResults( plan, report, version, freshness, outcome, reason, resourceRecovery,
        outline );
    String measurement = attribute( xml, XmlLabels.XML_ALLOCATIONS_MEASURED );
    results.m_measured = Boolean.parseBoolean( measurement );
    if ( !isBoolean( measurement ) )
      results.discardAllocations( SavedAttribute.of( xml, measurement ), null, XmlLabels.XML_ALLOCATIONS_MEASURED,
          "Invalid allocation measurement status" );

    results.reportUnsupportedAttributes( xml, null, HEADER_FIELDS );
    return results;
  }

  /****************************************** isBoolean ******************************************/
  private static boolean isBoolean( String text )
  {
    // accept only the values written by the version 3 codec
    return "true".equals( text ) || "false".equals( text );
  }

  /******************************************* discard *******************************************/
  private static void discard( XMLStreamReader xml, PlanLoadReport report, String field, String reason )
      throws XMLStreamException
  {
    // skip an unusable cache while still checking its XML structure
    report.record( xml.getLocation(), XmlLabels.XML_SCHEDULE_RESULTS, null, field, attribute( xml, field ), reason,
        "Opened the plan without the saved schedule" );
    XmlTraversal.skipElement( xml );
  }

  /****************************************** readRecords ****************************************/
  void readRecords( XMLStreamReader xml ) throws XMLStreamException
  {
    // stage task and allocation records at their closing tags
    String namespace = xml.getNamespaceURI();
    boolean allocationStarted = false;
    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return;
      if ( !xml.isStartElement() )
      {
        m_report.unexpectedText( xml, XmlLabels.XML_SCHEDULE_RESULTS, null );
        continue;
      }

      if ( XmlTraversal.skipForeignElement( xml, namespace, m_report, XmlLabels.XML_SCHEDULE_RESULTS, null ) )
        continue;
      String element = xml.getLocalName();
      if ( XmlLabels.XML_TASK_RESULT.equals( element ) )
      {
        if ( allocationStarted && m_measured )
          discardAllocations( SavedAttribute.of( xml, attribute( xml, XmlLabels.XML_ID ) ), null, element,
              "Task results must precede allocation rows" );
        readTaskRecord( xml );
      }
      else if ( XmlLabels.XML_ALLOCATION.equals( element ) )
      {
        // after the first table failure, scan the remaining rows for XML syntax only
        if ( m_measured )
          readAllocationRecord( xml );
        else
        {
          if ( !allocationStarted )
            discardAllocations( SavedAttribute.of( xml, describeAttributes( xml ) ), null, element,
                "Allocation rows require measured results" );
          XmlTraversal.skipElement( xml );
        }
        allocationStarted = true;
      }
      else
      {
        m_report.unsupportedElement( xml, XmlLabels.XML_SCHEDULE_RESULTS, null );
        XmlTraversal.skipElement( xml );
      }
    }
    throw new XMLStreamException( "Failed to find end of schedule results", xml.getLocation() );
  }

  /**************************************** readTaskRecord ***************************************/
  private void readTaskRecord( XMLStreamReader xml ) throws XMLStreamException
  {
    // isolate invalid or ambiguous result rows without installing any task fields
    var id = SavedAttribute.of( xml, attribute( xml, XmlLabels.XML_ID ) );
    int row = -1;
    boolean knownRow = false;
    TaskResult result;
    try
    {
      row = Integer.parseInt( id.value() );
      if ( row < 0 || row >= m_results.length )
        throw new IOException( "Invalid scheduled task id " + row );
      if ( m_outline.excludedRows().get( row ) )
        throw new IOException( "Scheduled task " + row + " was excluded from the recovered outline" );
      if ( row != 0 && m_plan.getTask( row ).isBlank() )
        throw new IOException( "Invalid scheduled task id " + row );
      knownRow = true;
      if ( m_resultIds[row] != null )
        throw new IOException( "Duplicated scheduled task id " + row + "; first occurrence at line "
            + m_resultIds[row].line() + ", column " + m_resultIds[row].column() );

      if ( row != 0 && m_outline.incompleteAncestors().get( row ) && !m_hierarchy.hasChildren( row ) )
        throw new IOException( "Saved outline role is uncertain for task " + row );
      result = readTask( xml, row );
      result.validateIntrinsic( row );
    }
    catch ( IOException | IllegalArgumentException | DateTimeException | ArithmeticException failure )
    {
      var saved = SavedAttribute.of( xml, describeAttributes( xml ) );
      XmlTraversal.skipElement( xml );
      // an unfinished duplicate cannot invalidate an earlier complete result
      if ( knownRow )
      {
        if ( m_resultIds[row] == null )
          m_resultIds[row] = id;
        m_results[row] = null;
      }
      rejectTask( saved, id.value(), failure.getMessage() );
      return;
    }

    reportUnsupportedAttributes( xml, id.value(), TASK_FIELDS );
    boolean empty = XmlTraversal.readEmptyRecord( xml );
    m_resultIds[row] = id;
    if ( empty )
      m_results[row] = result;
    else
      rejectTask( id, id.value(), "Task result must have no nested content" );
  }

  /****************************************** rejectTask *****************************************/
  private void rejectTask( SavedAttribute saved, String id, String reason )
  {
    // track task result loss independently of any damage to the allocation table
    m_resultLost = true;
    m_report.record( saved, XmlLabels.XML_SCHEDULE_RESULTS, id, XmlLabels.XML_TASK_RESULT, reason,
        "Omitted the task result" );
  }

  /*************************************** readAllocationRecord **********************************/
  private void readAllocationRecord( XMLStreamReader xml ) throws XMLStreamException
  {
    // keep one primitive builder, discarding the whole table if any allocation is unreliable
    var savedId = SavedAttribute.of( xml, attribute( xml, XmlLabels.XML_TASK_ID ) );
    AllocationRow row;
    try
    {
      row = readAllocation( xml );
    }
    catch ( IOException | IllegalArgumentException failure )
    {
      var saved = SavedAttribute.of( xml, describeAttributes( xml ) );
      int resource = savedResourceId( xml );
      XmlTraversal.skipElement( xml );
      m_repairedResourceUsed |= m_resourceRecovery.excludedRows().contains( resource )
          || resource >= 0 && resource < m_plan.getResources().size()
              && m_resourceRecovery.changedResources().contains( m_plan.getResource( resource ) );
      discardAllocations( saved, savedId.value(), XmlLabels.XML_ALLOCATION, failure.getMessage() );
      return;
    }

    if ( !XmlTraversal.readEmptyRecord( xml ) )
    {
      discardAllocations( savedId, savedId.value(), XmlLabels.XML_ALLOCATION,
          "Allocation must have no nested content" );
      return;
    }

    try
    {
      if ( m_allocations == null )
        m_allocations = allocationBuilder();
      var resource = m_plan.getResource( row.resource() );
      m_repairedResourceUsed |= m_resourceRecovery.changedResources().contains( resource );
      m_allocations.addInterval( m_plan.getTask( row.task() ), resource, row.start(), row.end(), row.quantity(),
          row.workMillis(), row.workDays() );
      if ( row.resource() == 0 )
        m_unassignedRows.putIfAbsent( row.task(), savedId );
    }
    catch ( IOException | IllegalArgumentException failure )
    {
      var saved = new SavedAttribute( row.toString(), savedId.line(), savedId.column() );
      discardAllocations( saved, savedId.value(), XmlLabels.XML_ALLOCATION, failure.getMessage() );
    }
  }

  /**************************************** savedResourceId ***************************************/
  private static int savedResourceId( XMLStreamReader xml )
  {
    // recognise the resource of a rejected allocation when the ID itself can still be decoded
    try
    {
      return Integer.parseInt( attribute( xml, XmlLabels.XML_RESOURCE_ID ) );
    }
    catch ( NumberFormatException failure )
    {
      return -1;
    }
  }

  /**************************************** allocationBuilder ************************************/
  private AllocationStore.Builder allocationBuilder() throws IOException
  {
    // bind final row identities, leaving the check against current assignments until freshness is resolved
    if ( m_plan.getResources().isEmpty() )
      throw new IOException( "Allocation results require the Unassigned resource" );
    var resources = new ArrayList<Resource>();
    resources.add( m_plan.getResource( 0 ) );
    for ( int id = 1; id < m_plan.getResources().size(); id++ )
      if ( !m_plan.getResource( id ).isBlank() )
        resources.add( m_plan.getResource( id ) );

    var tasks = new ArrayList<Task>();
    for ( int id = 1; id < m_results.length; id++ )
      if ( !m_plan.getTask( id ).isBlank() && !m_hierarchy.hasChildren( id ) )
        tasks.add( m_plan.getTask( id ) );
    return AllocationStore.Builder.forRetainedResults( tasks, resources );
  }

  /**************************************** readAllocation ****************************************/
  private AllocationRow readAllocation( XMLStreamReader xml ) throws IOException
  {
    // decode and check participant IDs before the allocation is committed to the builder
    if ( xml.getAttributeCount() != 7 )
      throw new IOException( "Allocation row requires seven attributes" );

    int task = Integer.parseInt( attribute( xml, XmlLabels.XML_TASK_ID ) );
    int resource = Integer.parseInt( attribute( xml, XmlLabels.XML_RESOURCE_ID ) );
    if ( task <= 0 || task >= m_results.length || m_plan.getTask( task ).isBlank() )
      throw new IOException( "Invalid allocation task id " + task );
    if ( m_hierarchy.hasChildren( task ) )
      throw new IOException( "Allocation cannot refer to summary task " + task );
    if ( resource < 0 || resource >= m_plan.getResources().size()
        || resource != 0 && m_plan.getResource( resource ).isBlank() )
      throw new IOException( "Invalid allocation resource id " + resource );
    long start = Long.parseLong( attribute( xml, XmlLabels.XML_START_MILLIS ) );
    long end = Long.parseLong( attribute( xml, XmlLabels.XML_END_MILLIS ) );
    double quantity = allocationDecimal( xml, XmlLabels.XML_QUANTITY );
    double workMillis = allocationDecimal( xml, XmlLabels.XML_WORK_MILLIS );
    double workDays = allocationDecimal( xml, XmlLabels.XML_WORK_DAYS );
    return new AllocationRow( task, resource, start, end, quantity, workMillis, workDays );
  }

  /************************************** discardAllocations *************************************/
  private void discardAllocations( SavedAttribute saved, String id, String field, String reason )
  {
    // release buffered rows and preserve the unknown-measurement state
    m_allocations = null;
    m_measured = false;
    m_report.record( saved, XmlLabels.XML_SCHEDULE_RESULTS, id, field, reason, "Marked allocations unavailable" );
  }

  /*************************************** describeAttributes ************************************/
  private static String describeAttributes( XMLStreamReader xml )
  {
    // capture the original fields only for a row that is being reported
    var fields = new StringBuilder();
    for ( int i = 0; i < xml.getAttributeCount(); i++ )
    {
      if ( i != 0 )
        fields.append( ", " );
      fields.append( xml.getAttributeLocalName( i ) ).append( '=' ).append( xml.getAttributeValue( i ) );
    }
    return fields.toString();
  }

  /*********************************** reportUnsupportedAttributes *******************************/
  private void reportUnsupportedAttributes( XMLStreamReader xml, String recordId, Set<String> supported )
  {
    // report fields that the current cache format cannot retain
    for ( int i = 0; i < xml.getAttributeCount(); i++ )
    {
      String name = xml.getAttributeLocalName( i );
      if ( xml.getAttributeNamespace( i ) != null || !supported.contains( name ) )
        m_report.unsupportedAttribute( xml, XmlLabels.XML_SCHEDULE_RESULTS, recordId, name,
            xml.getAttributeValue( i ) );
    }
  }

  /*************************************** allocationDecimal *************************************/
  private static double allocationDecimal( XMLStreamReader xml, String name ) throws IOException
  {
    // each measured row requires both credits and its quantity
    String text = attribute( xml, name );
    if ( text == null )
      throw new IOException( "Missing allocation " + name );
    return decimal( text, "allocation " + name );
  }

  /******************************************* decimal *******************************************/
  private static double decimal( String text, String field ) throws IOException
  {
    // require a finite decimal and reject underflow that would silently change a measured quantity to zero
    var number = RESULT_DECIMAL.matcher( text );
    if ( !number.matches() )
      throw new IOException( "Invalid " + field );

    double value = Double.parseDouble( text );
    if ( !Double.isFinite( value )
        || value == 0.0 && number.group( 1 ).chars().anyMatch( digit -> digit >= '1' && digit <= '9' ) )
      throw new IOException( "Invalid " + field );
    return value;
  }

  /******************************************* readTask ******************************************/
  private static TaskResult readTask( XMLStreamReader xml, int row ) throws IOException
  {
    // decode cached dates, quantities and warnings for one task
    var timing = new TaskTiming( date( xml, XmlLabels.XML_START ), date( xml, XmlLabels.XML_END ),
        attribute( xml, XmlLabels.XML_START_STATUS ), attribute( xml, XmlLabels.XML_END_STATUS ),
        date( xml, XmlLabels.XML_ROUNDED_END ) );
    String unit = attribute( xml, XmlLabels.XML_DURATION_UNIT );
    var values = new TaskCalculatedValues( number( xml, XmlLabels.XML_DURATION ),
        unit == null ? null : Unit.valueOf( unit ), number( xml, XmlLabels.XML_WORK_MILLIS ),
        number( xml, XmlLabels.XML_WORK_DAYS ) );
    var warnings = EnumSet.noneOf( TaskWarning.class );
    String codes = attribute( xml, XmlLabels.XML_WARNINGS );
    if ( codes != null )
      for ( String code : codes.split( " ", -1 ) )
        if ( !warnings.add( TaskWarning.valueOf( code ) ) )
          throw new IOException( "Duplicate scheduling warning for task " + row );

    return new TaskResult( timing, values, warnings );
  }

  /******************************************* publish *******************************************/
  void publish( boolean recoveredInputs, boolean incompleteSection )
  {
    // check current inputs only after their recovery decisions are known
    if ( incompleteSection )
    {
      m_resultLost = true;
      m_measured = false;
      m_allocations = null;
    }
    recoveredInputs |= m_repairedResourceUsed;
    boolean savedStale = Boolean.parseBoolean( m_freshness.value() );
    boolean stale = savedStale || recoveredInputs;
    boolean complete = m_outcome == ScheduleOutcome.COMPLETE;
    boolean emptyProject = !m_hierarchy.hasChildren( 0 );
    var missingInSubtree = (BitSet) m_outline.incompleteAncestors().clone();
    int usable = 0;
    for ( int row = 0; row < m_results.length; row++ )
    {
      Task task = m_plan.getTask( row );
      if ( row != 0 && task.isBlank() )
        continue;
      TaskResult result = m_results[row];
      if ( result == null )
      {
        if ( m_resultIds[row] == null )
          rejectTask( new SavedAttribute( null, m_version.line(), m_version.column() ), Integer.toString( row ),
              "Missing schedule result for task " + row );
      }
      else if ( !stale )
        try
        {
          result.validateAgainstInputs( task, row, row == 0 || m_hierarchy.hasChildren( row ), complete, emptyProject );
        }
        catch ( IllegalArgumentException failure )
        {
          rejectTask( m_resultIds[row], Integer.toString( row ), failure.getMessage() );
          m_results[row] = null;
        }

      if ( m_results[row] == null )
        missingInSubtree.set( row );
      else
        usable++;
    }

    if ( usable == 0 )
    {
      m_report.record( m_version, XmlLabels.XML_SCHEDULE_RESULTS, null, XmlLabels.XML_VERSION,
          "No trustworthy task results were found", "Opened the plan without the saved schedule" );
      return;
    }

    ScheduleOutcome outcome = m_outcome;
    String reason = m_reason;
    var results = new IdentityHashMap<Task, TaskResult>();
    if ( m_resultLost )
    {
      stale = true;
      outcome = ScheduleOutcome.PARTIAL;
      reason = incompleteSection ? "The saved schedule results section was incomplete"
          : "Some saved task results could not be restored";
      var savedOutcome = new SavedAttribute( m_outcome.name(), m_version.line(), m_version.column() );
      m_report.record( savedOutcome, XmlLabels.XML_SCHEDULE_RESULTS, null, XmlLabels.XML_OUTCOME, reason,
          "Kept valid timings as an out-of-date partial schedule and marked allocations unavailable" );
      m_measured = false;
      m_allocations = null;

      // propagate missing descendants up the outline once, so independent summaries keep their totals
      for ( int row = m_results.length - 1; row > 0; row-- )
        if ( missingInSubtree.get( row ) )
          missingInSubtree.set( m_hierarchy.getParentIndex( row ) );
    }
    else if ( recoveredInputs && !savedStale )
      m_report.record( m_freshness, XmlLabels.XML_SCHEDULE_RESULTS, null, XmlLabels.XML_OUT_OF_DATE,
          "Scheduling inputs were repaired while loading", "Kept the saved schedule and marked it out of date" );

    for ( int row = 0; row < m_results.length; row++ )
    {
      Task task = m_plan.getTask( row );
      if ( row != 0 && task.isBlank() )
        continue;
      TaskResult result = m_results[row];
      if ( result == null )
        result = new TaskResult( new TaskTiming(), TaskCalculatedValues.empty(), Set.of() );
      else if ( missingInSubtree.get( row ) )
      {
        // keep the saved dates and deadline warning, but omit measurements based on incomplete descendants
        var warnings = EnumSet.noneOf( TaskWarning.class );
        warnings.addAll( result.warnings() );
        warnings.remove( TaskWarning.ZERO_WORK );
        result = new TaskResult( result.timing(), TaskCalculatedValues.empty(), warnings );
      }
      results.put( task, result );
    }

    var allocations = finishAllocations( stale );
    m_plan.publishSchedule( results, allocations, m_measured, outcome, reason, stale );
  }

  /************************************** finishAllocations **************************************/
  private AllocationStore finishAllocations( boolean stale )
  {
    // finalise the entire table only when the result still has trustworthy participant bindings
    if ( !stale && m_allocations != null )
      for ( var entry : m_unassignedRows.entrySet() )
        if ( m_plan.getTask( entry.getKey() ).getValue( Task.FIELD.Resources.ordinal() ) != null )
        {
          var saved = entry.getValue();
          discardAllocations( saved, saved.value(), XmlLabels.XML_ALLOCATION,
              "Unassigned capacity requires an unassigned task" );
          break;
        }
    if ( m_allocations != null )
      try
      {
        return m_allocations.build();
      }
      catch ( IllegalArgumentException failure )
      {
        discardAllocations( m_version, null, XmlLabels.XML_ALLOCATION, failure.getMessage() );
      }
    return AllocationStore.empty();
  }

  /******************************************* attribute *****************************************/
  private static String attribute( XMLStreamReader xml, String name )
  {
    // read an unqualified attribute on the current element
    return xml.getAttributeValue( null, name );
  }

  /********************************************* date ********************************************/
  private static DateTime date( XMLStreamReader xml, String name ) throws IOException
  {
    // parse a cached date if the attribute is present
    String value = attribute( xml, name );
    if ( value == null )
      return null;
    DateTime date = DateTime.parse( value );
    if ( date == null )
      throw new IOException( "Missing date-time for " + name );
    return date;
  }

  /******************************************** number *******************************************/
  private static Double number( XMLStreamReader xml, String name ) throws IOException
  {
    // parse a cached quantity while preserving the distinction between missing and zero
    String value = attribute( xml, name );
    return value == null ? null : decimal( value, "task result " + name );
  }
}
