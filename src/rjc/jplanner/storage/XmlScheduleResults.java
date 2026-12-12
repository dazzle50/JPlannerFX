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
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.regex.Pattern;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.schedule.AllocationStore;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskHierarchy;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/******************** Reads and writes retained results for bounded scheduling *******************/
/*************************************************************************************************/

final class XmlScheduleResults
{
  private static final String  RESULTS_VERSION = "3";                                                                  // calendar-backed allocation bounds
  private static final Pattern RESULT_DECIMAL  = Pattern.compile( "([+-]?[0-9]+(?:\\.[0-9]+)?)(?:[eE][+-]?[0-9]+)?" ); // stored
                                                                                                                       // quantities and credits

  /***************************************** constructor *****************************************/
  private XmlScheduleResults()
  {
    // keep this XML mapper static
  }

  /******************************************** write ********************************************/
  static void write( Plan plan, XmlWriter xml, TaskHierarchy hierarchy ) throws IOException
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
      validateResult( task, row, summary, stale, complete, emptyProject, timing, values );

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
      writeAllocations( plan, xml, allocations, hierarchy );
    xml.endElement();
  }

  /**************************************** writeAllocations **************************************/
  private static void writeAllocations( Plan plan, XmlWriter xml, AllocationStore allocations, TaskHierarchy hierarchy )
      throws IOException
  {
    // write the seven stored fields with participant identities mapped to the current file's ids
    var taskIds = new IdentityHashMap<Task, Integer>();
    for ( int id = 1; id < plan.getTasks().size(); id++ )
      if ( !plan.getTask( id ).isBlank() )
        taskIds.put( plan.getTask( id ), id );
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
      Integer task = taskIds.get( allocations.getTask( row ) );
      Integer resource = resourceIds.get( allocations.getResource( row ) );
      if ( task == null || resource == null )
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

  /********************************************* read ********************************************/
  static void read( Plan plan, XMLStreamReader xml ) throws IOException, XMLStreamException
  {
    // restore one retained attempt after its task inputs and row identities have been loaded
    if ( plan.getTasks().isEmpty() )
      throw new IOException( "Schedule results must follow task data" );
    var hierarchy = plan.getTasks().buildHierarchy();
    if ( !RESULTS_VERSION.equals( attribute( xml, XmlLabels.XML_VERSION ) ) )
      throw new IOException( "Unsupported schedule results version" );
    String measurement = attribute( xml, XmlLabels.XML_ALLOCATIONS_MEASURED );
    if ( !( "true".equals( measurement ) || "false".equals( measurement ) ) )
      throw new IOException( "Invalid allocation measurement status" );
    boolean measured = Boolean.parseBoolean( measurement );
    var outcome = ScheduleOutcome.valueOf( attribute( xml, XmlLabels.XML_OUTCOME ) );
    String freshness = attribute( xml, XmlLabels.XML_OUT_OF_DATE );
    if ( !( "true".equals( freshness ) || "false".equals( freshness ) ) )
      throw new IOException( "Invalid schedule result freshness" );
    boolean stale = Boolean.parseBoolean( freshness );
    String reason = attribute( xml, XmlLabels.XML_REASON );

    boolean[] seen = new boolean[plan.getTasks().size()];
    boolean complete = outcome == ScheduleOutcome.COMPLETE && !stale;
    boolean emptyProject = complete && plan.getTasks().getNotNullCount() == 0;
    AllocationStore.Builder allocations = null;
    while ( xml.nextTag() == XMLStreamConstants.START_ELEMENT )
    {
      String element = xml.getLocalName();
      if ( XmlLabels.XML_ALLOCATION.equals( element ) )
      {
        if ( !measured )
          throw new IOException( "Allocation rows require measured results" );

        if ( allocations == null )
        {
          if ( plan.getResources().isEmpty() )
            throw new IOException( "Allocation results require the Unassigned resource" );
          var resources = new ArrayList<Resource>();
          resources.add( plan.getResource( 0 ) );
          for ( int id = 1; id < plan.getResources().size(); id++ )
            if ( !plan.getResource( id ).isBlank() )
              resources.add( plan.getResource( id ) );
          var tasks = new ArrayList<Task>();
          for ( int id = 1; id < seen.length; id++ )
            if ( !plan.getTask( id ).isBlank() && !hierarchy.hasChildren( id ) )
              tasks.add( plan.getTask( id ) );
          allocations = stale ? AllocationStore.Builder.forRetainedResults( tasks, resources )
              : new AllocationStore.Builder( tasks, resources );
        }
        readAllocation( plan, xml, allocations, hierarchy );
        continue;
      }
      if ( !XmlLabels.XML_TASK_RESULT.equals( element ) || allocations != null )
        throw new IOException( "Unexpected schedule result element " + xml.getLocalName() );
      int row = Integer.parseInt( attribute( xml, XmlLabels.XML_ID ) );
      if ( row < 0 || row >= seen.length || seen[row] || row != 0 && plan.getTask( row ).isBlank() )
        throw new IOException( "Invalid or duplicated scheduled task id " + row );

      readTask( plan, xml, row, hierarchy, stale, complete, emptyProject );
      seen[row] = true;
      if ( xml.nextTag() != XMLStreamConstants.END_ELEMENT )
        throw new IOException( "Task result must have no nested elements" );
    }
    for ( int row = 0; row < seen.length; row++ )
      if ( !seen[row] && ( row == 0 || !plan.getTask( row ).isBlank() ) )
        throw new IOException( "Missing schedule result for task " + row );

    // restore cached results without rerunning admission against possibly edited inputs
    if ( allocations != null )
      plan.setAllocations( allocations.build() );
    else if ( measured )
      plan.setAllocations( AllocationStore.empty() );
    plan.setScheduleOutcome( outcome, reason );
    if ( stale )
      plan.markScheduleOutOfDate();
  }

  /**************************************** readAllocation ****************************************/
  private static void readAllocation( Plan plan, XMLStreamReader xml, AllocationStore.Builder allocations,
      TaskHierarchy hierarchy ) throws IOException, XMLStreamException
  {
    // bind saved ids directly and retain endpoints and credits without applying a calendar
    if ( xml.getAttributeCount() != 7 )
      throw new IOException( "Allocation row requires seven attributes" );

    int task = Integer.parseInt( attribute( xml, XmlLabels.XML_TASK_ID ) );
    int resource = Integer.parseInt( attribute( xml, XmlLabels.XML_RESOURCE_ID ) );
    if ( task <= 0 || task >= plan.getTasks().size() || plan.getTask( task ).isBlank() )
      throw new IOException( "Invalid allocation task id " + task );
    if ( hierarchy.hasChildren( task ) )
      throw new IOException( "Allocation cannot refer to summary task " + task );
    if ( resource < 0 || resource >= plan.getResources().size()
        || resource != 0 && plan.getResource( resource ).isBlank() )
      throw new IOException( "Invalid allocation resource id " + resource );

    long start = Long.parseLong( attribute( xml, XmlLabels.XML_START_MILLIS ) );
    long end = Long.parseLong( attribute( xml, XmlLabels.XML_END_MILLIS ) );
    double quantity = allocationDecimal( xml, XmlLabels.XML_QUANTITY );
    double workMillis = allocationDecimal( xml, XmlLabels.XML_WORK_MILLIS );
    double workDays = allocationDecimal( xml, XmlLabels.XML_WORK_DAYS );
    allocations.addInterval( plan.getTask( task ), plan.getResource( resource ), start, end, quantity, workMillis,
        workDays );
    if ( xml.nextTag() != XMLStreamConstants.END_ELEMENT )
      throw new IOException( "Allocation must have no nested elements" );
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
  private static void readTask( Plan plan, XMLStreamReader xml, int row, TaskHierarchy hierarchy, boolean stale,
      boolean complete, boolean emptyProject ) throws IOException
  {
    // read and install cached dates, quantities and warnings for one task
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

    Task task = plan.getTask( row );
    boolean summary = row == 0 || hierarchy.hasChildren( row );
    validateResult( task, row, summary, stale, complete, emptyProject, timing, values );

    // only stale results may have fixed dates that differ from the current inputs
    plan.getTasks().setScheduledTiming( row, hierarchy, timing, stale );
    task.setCalculatedValues( values );
    task.setWarnings( warnings );
  }

  /**************************************** validateResult ***************************************/
  private static void validateResult( Task task, int row, boolean summary, boolean stale, boolean complete,
      boolean emptyProject, TaskTiming timing, TaskCalculatedValues values ) throws IOException
  {
    // validate a fresh attempt against its inputs while allowing edits alongside retained stale results
    if ( stale )
      return;

    if ( !summary && task.getTaskType().hasFixedWork() )
    {
      TimeSpan target = (TimeSpan) task.getValue( Task.FIELD.Work.ordinal() );
      if ( target == null )
        throw new IOException( "Missing work target for scheduled task " + row );
      if ( target.getUnit() != Unit.SECONDS && target.getUnit() != Unit.MINUTES && target.getUnit() != Unit.HOURS
          && target.getUnit() != Unit.DAYS )
        throw new IOException( "Invalid work target unit for scheduled task " + row );
    }

    if ( complete )
      validateComplete( task, row, summary, emptyProject, timing, values );
    else
    {
      validatePartialDates( row, timing );
      if ( values.getDuration() != null )
        validateDuration( task, row, summary, timing, values );
    }
  }

  /************************************* validatePartialDates ************************************/
  private static void validatePartialDates( int row, TaskTiming timing ) throws IOException
  {
    // validate partial dates while allowing a known normal finish after rounding fails
    if ( timing.getRoundedEnd() != null && timing.getEndStatus() != null )
      throw new IOException( "Rounded finish conflicts with end status for scheduled task " + row );

    DateTime start = timing.getStart();
    DateTime finish = timing.getEnd();
    // preserve compatibility with older project results while requiring a valid start on outlined rows
    if ( row != 0 && timing.getRoundedEnd() != null && ( start == null || timing.getStartStatus() != null ) )
      throw new IOException( "Rounded finish requires a validated start for scheduled task " + row );

    // compare only validated dates since an entered date can still be shown with a conflict
    if ( start != null && finish != null && timing.getStartStatus() == null && timing.getEndStatus() == null
        && start.toSerialMilliseconds() > finish.toSerialMilliseconds() )
      throw new IOException( "Finish precedes start for scheduled task " + row );
  }

  /*************************************** validateComplete **************************************/
  private static void validateComplete( Task task, int row, boolean summary, boolean emptyProject, TaskTiming timing,
      TaskCalculatedValues values ) throws IOException
  {
    // require the dates and quantities expected for a complete result
    if ( values.getWorkMillis() == null || values.getWorkDays() == null )
      throw new IOException( "Missing calculated work for scheduled task " + row );
    if ( emptyProject )
    {
      // an empty calculation can complete without producing any project dates
      if ( timing.getStart() != null || timing.getEnd() != null || timing.getRoundedEnd() != null )
        throw new IOException( "Empty project cannot have scheduled dates" );
      if ( values.getDuration() != null )
        throw new IOException( "Empty project cannot have a calculated duration" );
      return;
    }

    validateDuration( task, row, summary, timing, values );
  }

  /*************************************** validateDuration ***************************************/
  private static void validateDuration( Task task, int row, boolean summary, TaskTiming timing,
      TaskCalculatedValues values ) throws IOException
  {
    // a duration requires a validated span and the unit used by the scheduling calculation
    if ( timing.getStart() == null || timing.getRoundedEnd() == null || timing.getStartStatus() != null
        || timing.getEndStatus() != null
        || timing.getStart().toSerialMilliseconds() > timing.getEnd().toSerialMilliseconds() )
      throw new IOException( "Incomplete dates for scheduled task " + row );

    // fixed periods, fixed work and summaries measure equivalent days independently of a duration target
    TaskType type = task.getTaskType();
    Unit unit = summary || type == TaskType.FIXED_PERIOD || type.hasFixedWork() ? Unit.DAYS
        : ( (TimeSpan) task.getValue( Task.FIELD.Duration.ordinal() ) ).getUnit();
    // elapsed tasks can have complete dates while their calculated duration is unavailable in this format
    Unit expected = switch ( unit )
    {
      case SECONDS, MINUTES, HOURS, DAYS -> unit;
      case WEEKS, MONTHS, YEARS -> null;
    };
    if ( values.getDurationUnit() != expected )
      throw new IOException( "Invalid calculated duration for scheduled task " + row );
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
