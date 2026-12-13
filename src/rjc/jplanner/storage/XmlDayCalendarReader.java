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

import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.WorkPeriod;
import rjc.jplanner.storage.PlanLoadReport.SavedAttribute;
import rjc.jplanner.storage.XmlTraversal.SavedRecord;
import rjc.table.data.types.Date;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************** Reads and resolves saved day positions and calendar IDs ********************/
/*************************************************************************************************/

final class XmlDayCalendarReader
{
  // definitions remain independent of collection indexes until all input sections have been read
  private record DayDefinition( int position, SavedRecord saved, int weight, List<WorkPeriod> periods, boolean changed )
  {
  }

  // a normal slot or date exception with its saved day reference
  private record CalendarEntry( String element, SavedRecord saved )
  {
  }

  // a complete saved calendar and its unresolved entries
  private record CalendarDefinition( Integer id, SavedRecord saved, List<CalendarEntry> entries )
  {
    /****************************************** sameData *******************************************/
    boolean sameData( CalendarDefinition other )
    {
      // ignore source locations when comparing two occurrences of the same saved ID
      if ( !saved.fields().equals( other.saved.fields() ) || entries.size() != other.entries.size() )
        return false;
      for ( int index = 0; index < entries.size(); index++ )
      {
        var first = entries.get( index );
        var second = other.entries.get( index );
        if ( !first.element().equals( second.element() ) || !first.saved().fields().equals( second.saved().fields() ) )
          return false;
      }
      return true;
    }
  }

  private final ArrayList<DayDefinition>      m_days             = new ArrayList<>(); // one entry per source position, including rejected definitions
  private final ArrayList<CalendarDefinition> m_calendars        = new ArrayList<>(); // complete saved calendars in source order
  private final HashMap<Integer, DayType>     m_daysByPosition   = new HashMap<>();   // surviving day identities at original positions
  private final HashMap<Integer, Calendar>    m_calendarsById    = new HashMap<>();   // unambiguous saved calendar IDs
  private final HashSet<DayType>              m_changedDays      = new HashSet<>();   // days with scheduling changes
  private final HashSet<Calendar>             m_changedCalendars = new HashSet<>();   // cycles or exceptions with scheduling changes

  /******************************************* readDays *******************************************/
  void readDays( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // retain an original position for every day, even if its definition fails validation
    String namespace = xml.getNamespaceURI();
    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return;
      if ( !xml.isStartElement() )
      {
        report.unexpectedText( xml, XmlLabels.XML_DAY_DATA, null );
        continue;
      }
      if ( XmlTraversal.skipForeignElement( xml, namespace, report, XmlLabels.XML_DAY_DATA, null ) )
        continue;
      if ( XmlLabels.XML_DAY.equals( xml.getLocalName() ) )
        m_days.add( readDay( xml, report ) );
      else
      {
        report.unsupportedElement( xml, XmlLabels.XML_DAY_DATA, null );
        XmlTraversal.skipElement( xml );
      }
    }
    throw new XMLStreamException( "Failed to find end of day data", xml.getLocation() );
  }

  /******************************************* readDay ********************************************/
  private DayDefinition readDay( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // decode the day weight and keep valid work periods in their original order
    String section = XmlLabels.XML_DAY_DATA;
    String namespace = xml.getNamespaceURI();
    var saved = XmlTraversal.snapshot( xml, report, section, null );
    int original = m_days.size();
    int position = original;
    String id = saved.field( XmlLabels.XML_ID ).value();
    if ( id != null )
      try
      {
        position = XmlTraversal.nonNegativeId( id, "Day position" );
      }
      catch ( IllegalArgumentException failure )
      {
        report.record( saved.field( XmlLabels.XML_ID ), section, Integer.toString( original ), XmlLabels.XML_ID,
            failure.getMessage(), "Used source position " + original );
      }

    String day = Integer.toString( position );
    reportExtraFields( saved, report, section, day, XmlLabels.XML_ID, XmlLabels.XML_NAME, XmlLabels.XML_WORK );
    XmlHundredths weight;
    try
    {
      weight = XmlHundredths.parse( saved.field( XmlLabels.XML_WORK ).value(), 999, "Day weight" );
    }
    catch ( IllegalArgumentException failure )
    {
      report.record( saved.describe(), section, day, XmlLabels.XML_WORK, failure.getMessage(),
          "Excluded the day and left its source position unavailable" );
      XmlTraversal.skipElement( xml );
      return new DayDefinition( position, saved, -1, List.of(), false );
    }

    var periods = new ArrayList<WorkPeriod>();
    boolean changed = weight.rounded();
    int period = 0;
    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
      {
        if ( weight.rounded() )
          report.record( saved.field( XmlLabels.XML_WORK ), section, day, XmlLabels.XML_WORK,
              "Day weight uses more precision than the model stores",
              "Used " + XmlHundredths.format( weight.value() ) );
        return new DayDefinition( position, saved, weight.value(), periods, changed );
      }
      if ( !xml.isStartElement() )
      {
        report.unexpectedText( xml, section, day );
        continue;
      }
      if ( XmlTraversal.skipForeignElement( xml, namespace, report, section, day ) )
        continue;
      if ( XmlLabels.XML_PERIOD.equals( xml.getLocalName() ) )
      {
        changed |= !readPeriod( xml, report, day + ", period " + period, periods );
        period++;
      }
      else
      {
        report.unsupportedElement( xml, section, day );
        XmlTraversal.skipElement( xml );
      }
    }
    throw new XMLStreamException( "Failed to find end of day definition", xml.getLocation() );
  }

  /****************************************** readPeriod ******************************************/
  private static boolean readPeriod( XMLStreamReader xml, PlanLoadReport report, String id, List<WorkPeriod> periods )
      throws XMLStreamException
  {
    // use the model's ordering and limit rules before keeping another interval
    String section = XmlLabels.XML_DAY_DATA;
    var saved = XmlTraversal.snapshot( xml, report, section, id );
    reportExtraFields( saved, report, section, id, XmlLabels.XML_ID, XmlLabels.XML_START, XmlLabels.XML_END );
    XmlTraversal.skipChildren( xml, report, section, id );

    try
    {
      String start = saved.field( XmlLabels.XML_START ).value();
      String end = saved.field( XmlLabels.XML_END ).value();
      if ( start == null || end == null )
        throw new IllegalArgumentException( "A work period requires both start and end times" );
      var proposed = new ArrayList<>( periods );
      proposed.add( new WorkPeriod( Time.parse( start ), Time.parse( end ) ) );
      periods.add( DayType.validatedPeriods( proposed ).getLast() );
      return true;
    }
    catch ( IllegalArgumentException | DateTimeException | ArithmeticException failure )
    {
      report.record( saved.describe(), section, id, XmlLabels.XML_PERIOD, failure.getMessage(),
          "Omitted the work period" );
      return false;
    }
  }

  /***************************************** readCalendars ****************************************/
  void readCalendars( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // stage complete calendar definitions without resolving their day references yet
    String section = XmlLabels.XML_CAL_DATA;
    String namespace = xml.getNamespaceURI();
    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return;
      if ( !xml.isStartElement() )
      {
        report.unexpectedText( xml, section, null );
        continue;
      }
      if ( XmlTraversal.skipForeignElement( xml, namespace, report, section, null ) )
        continue;
      if ( XmlLabels.XML_CALENDAR.equals( xml.getLocalName() ) )
        m_calendars.add( readCalendar( xml, report ) );
      else
      {
        report.unsupportedElement( xml, section, null );
        XmlTraversal.skipElement( xml );
      }
    }
    throw new XMLStreamException( "Failed to find end of calendar data", xml.getLocation() );
  }

  /***************************************** readCalendar *****************************************/
  private static CalendarDefinition readCalendar( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // snapshot the calendar header and each direct normal or exception entry
    String section = XmlLabels.XML_CAL_DATA;
    String namespace = xml.getNamespaceURI();
    var saved = XmlTraversal.snapshot( xml, report, section, null );
    String idText = saved.field( XmlLabels.XML_ID ).value();
    Integer id = null;
    try
    {
      id = XmlTraversal.nonNegativeId( idText, "Calendar ID" );
    }
    catch ( IllegalArgumentException failure )
    {
      report.record( saved.field( XmlLabels.XML_ID ), section, idText, XmlLabels.XML_ID, failure.getMessage(),
          "Kept any usable definition without a saved ID binding" );
    }
    reportExtraFields( saved, report, section, idText, XmlLabels.XML_ID, XmlLabels.XML_NAME, XmlLabels.XML_ANCHOR );

    var entries = new ArrayList<CalendarEntry>();
    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return new CalendarDefinition( id, saved, entries );
      if ( !xml.isStartElement() )
      {
        report.unexpectedText( xml, section, idText );
        continue;
      }
      if ( XmlTraversal.skipForeignElement( xml, namespace, report, section, idText ) )
        continue;
      String element = xml.getLocalName();
      if ( XmlLabels.XML_NORMAL.equals( element ) || XmlLabels.XML_EXCEPTION.equals( element ) )
      {
        var entry = XmlTraversal.snapshot( xml, report, section, idText );
        if ( XmlLabels.XML_NORMAL.equals( element ) )
          reportExtraFields( entry, report, section, idText, XmlLabels.XML_ID, XmlLabels.XML_DAY );
        else
          reportExtraFields( entry, report, section, idText, XmlLabels.XML_DATE, XmlLabels.XML_DAY );
        XmlTraversal.skipChildren( xml, report, section, idText );
        entries.add( new CalendarEntry( element, entry ) );
      }
      else
      {
        report.unsupportedElement( xml, section, idText );
        XmlTraversal.skipElement( xml );
      }
    }
    throw new XMLStreamException( "Failed to find end of calendar definition", xml.getLocation() );
  }

  /******************************************* resolve ********************************************/
  boolean resolve( Plan plan, PlanLoadReport report, SavedAttribute savedDefault, boolean explicitlyUnset )
  {
    // rebuild final identities from staged inputs before binding the default and resource calendars
    plan.getDayTypes().clear();
    plan.getCalendars().clear();
    m_daysByPosition.clear();
    m_calendarsById.clear();
    m_changedDays.clear();
    m_changedCalendars.clear();
    resolveDays( plan, report );

    var byId = new HashMap<Integer, CalendarDefinition>();
    var conflictedIds = new HashSet<Integer>();
    for ( var definition : m_calendars )
    {
      if ( definition.id() == null )
        continue;
      var previous = byId.putIfAbsent( definition.id(), definition );
      if ( previous != null && !previous.sameData( definition ) )
        conflictedIds.add( definition.id() );
    }

    // reserve supplied names and detect ambiguous references before resolving any definitions
    var names = new HashSet<String>();
    var ambiguousNames = new HashSet<String>();
    for ( var definition : m_calendars )
    {
      Integer id = definition.id();
      String name = calendarName( definition.saved().fields().get( XmlLabels.XML_NAME ) );
      if ( name == null || id != null && !conflictedIds.contains( id ) && byId.get( id ) != definition )
        continue;
      if ( !names.add( name ) || conflictedIds.contains( id ) )
        ambiguousNames.add( name );
    }
    String defaultName = calendarName( savedDefault.value() );
    if ( defaultName != null )
      names.add( defaultName );

    var byName = new HashMap<String, Calendar>();
    for ( var definition : m_calendars )
    {
      Integer id = definition.id();
      var saved = definition.saved();
      String idText = saved.field( XmlLabels.XML_ID ).value();
      if ( conflictedIds.contains( id ) )
      {
        report.record( saved.describe(), XmlLabels.XML_CAL_DATA, idText, XmlLabels.XML_ID,
            "Conflicting definitions for calendar ID " + id, "Excluded the definition and its saved ID binding" );
        continue;
      }
      if ( id != null && byId.get( id ) != definition )
      {
        report.record( saved.describe(), XmlLabels.XML_CAL_DATA, idText, XmlLabels.XML_ID,
            "Repeated identical calendar definition", "Kept one definition" );
        continue;
      }

      String original = saved.field( XmlLabels.XML_NAME ).value();
      String name = calendarName( original );
      if ( name != null && byName.containsKey( name ) )
        name = null;
      String usableName = name == null ? nextName( names, "Calendar", plan.getCalendars().size() + 1 ) : name;
      Calendar calendar = resolveCalendar( definition, usableName, report );
      if ( calendar == null )
        continue;

      if ( !usableName.equals( original ) )
        report.record( saved.field( XmlLabels.XML_NAME ), XmlLabels.XML_CAL_DATA, idText, XmlLabels.XML_NAME,
            "Calendar name is invalid, ambiguous or requires cleaning", "Used '" + usableName + "'" );
      plan.getCalendars().add( calendar );
      byName.put( usableName, calendar );
      if ( id != null )
        m_calendarsById.put( id, calendar );
    }

    return selectDefault( plan, report, savedDefault, explicitlyUnset, byName, ambiguousNames );
  }

  /****************************************** resolveDays *****************************************/
  private void resolveDays( Plan plan, PlanLoadReport report )
  {
    // a dropped or ambiguous definition must leave its original position unresolved
    var positions = new HashMap<Integer, DayDefinition>();
    var conflicts = new HashSet<Integer>();
    var reservedNames = new HashSet<String>();
    for ( var day : m_days )
    {
      var previous = positions.putIfAbsent( day.position(), day );
      if ( previous != null && ( !previous.saved().fields().equals( day.saved().fields() )
          || !previous.periods().equals( day.periods() ) || previous.changed() != day.changed() ) )
        conflicts.add( day.position() );
      String name = dayName( day.saved().field( XmlLabels.XML_NAME ).value() );
      if ( name != null && day.weight() >= 0 )
        reservedNames.add( name );
    }

    var names = new HashSet<String>();
    var loaded = new ArrayList<DayType>();
    for ( var day : m_days )
    {
      String id = Integer.toString( day.position() );
      if ( conflicts.contains( day.position() ) )
      {
        report.record( day.saved().describe(), XmlLabels.XML_DAY_DATA, id, XmlLabels.XML_ID,
            "Multiple definitions claim the same day position",
            "Excluded the definition and left its position unavailable" );
        continue;
      }
      if ( day.weight() < 0 )
        continue;
      if ( positions.get( day.position() ) != day )
      {
        report.record( day.saved().describe(), XmlLabels.XML_DAY_DATA, id, XmlLabels.XML_ID,
            "Repeated identical day definition", "Kept one definition" );
        continue;
      }

      String original = day.saved().field( XmlLabels.XML_NAME ).value();
      String name = dayName( original );
      if ( name == null || !names.add( name ) )
        name = nextName( reservedNames, "Day", loaded.size() + 1 );
      if ( !name.equals( original ) )
        report.record( day.saved().field( XmlLabels.XML_NAME ), XmlLabels.XML_DAY_DATA, id, XmlLabels.XML_NAME,
            "Day name is invalid, repeated or requires cleaning", "Used '" + name + "'" );

      var definition = new DayType( name, day.weight(), day.periods() );
      loaded.add( definition );
      m_daysByPosition.put( day.position(), definition );
      if ( day.changed() )
        m_changedDays.add( definition );
    }
    plan.getDayTypes().insertAll( 0, loaded );
  }

  /**************************************** resolveCalendar ***************************************/
  private Calendar resolveCalendar( CalendarDefinition definition, String name, PlanLoadReport report )
  {
    // accept the repeating cycle only when each original slot can be interpreted
    var saved = definition.saved();
    String id = saved.field( XmlLabels.XML_ID ).value();
    String section = XmlLabels.XML_CAL_DATA;
    Date anchor;
    try
    {
      String text = saved.field( XmlLabels.XML_ANCHOR ).value();
      if ( text == null )
        throw new IllegalArgumentException( "Calendar requires an anchor date" );
      anchor = Date.parse( text );
    }
    catch ( IllegalArgumentException | DateTimeException | ArithmeticException failure )
    {
      report.record( saved.describe(), section, id, XmlLabels.XML_ANCHOR, failure.getMessage(),
          "Excluded the calendar" );
      return null;
    }

    var normals = new HashMap<Integer, DayType>();
    var exceptions = new HashMap<Date, DayType>();
    boolean brokenCycle = false;
    boolean changedExceptions = false;
    int normalPosition = 0;
    for ( var entry : definition.entries() )
    {
      var fields = entry.saved();
      String dayText = fields.field( XmlLabels.XML_DAY ).value();
      if ( XmlLabels.XML_NORMAL.equals( entry.element() ) )
      {
        try
        {
          String slotText = fields.field( XmlLabels.XML_ID ).value();
          int slot = slotText == null ? normalPosition : XmlTraversal.nonNegativeId( slotText, "Normal cycle slot" );
          DayType day = resolveDay( dayText );
          if ( normals.putIfAbsent( slot, day ) != null )
            throw new IllegalArgumentException( "Repeated normal cycle slot " + slot );
        }
        catch ( IllegalArgumentException failure )
        {
          brokenCycle = true;
          report.record( fields.describe(), section, id, XmlLabels.XML_NORMAL, failure.getMessage(),
              "Could not restore normal cycle slot " + normalPosition );
        }
        normalPosition++;
      }
      else
      {
        var savedDate = fields.field( XmlLabels.XML_DATE ).value();
        try
        {
          if ( savedDate == null )
            throw new IllegalArgumentException( "Calendar exception requires a date" );
          Date date = Date.parse( savedDate );
          DayType day = resolveDay( dayText );
          DayType previous = exceptions.put( date, day );
          if ( previous != null )
          {
            changedExceptions |= previous != day;
            report.record( fields.describe(), section, id, XmlLabels.XML_EXCEPTION,
                previous == day ? "Repeated identical date exception" : "Conflicting exceptions for the same date",
                previous == day ? "Kept one definition" : "Used the later day '" + day.getName() + "'" );
          }
        }
        catch ( IllegalArgumentException | DateTimeException | ArithmeticException failure )
        {
          changedExceptions = true;
          var reference = new SavedAttribute( savedDate + ", day " + dayText, fields.position().line(),
              fields.position().column() );
          report.record( reference, section, id, XmlLabels.XML_EXCEPTION, failure.getMessage(),
              "Omitted the exception" );
        }
      }
    }

    var calendar = new Calendar( name, anchor );
    String cycleError = calendar.setValue( Calendar.FIELD.Cycle.ordinal(), normalPosition, false );
    if ( cycleError == null )
    {
      for ( int slot = 0; slot < normalPosition; slot++ )
        if ( !normals.containsKey( slot ) )
        {
          brokenCycle = true;
          break;
        }
    }
    if ( cycleError != null || brokenCycle )
    {
      report.record( saved.describe(), section, id, XmlLabels.XML_NORMAL,
          cycleError == null ? "The saved repeating cycle has an unresolved or ambiguous slot"
              : "Calendar requires a valid repeating cycle. " + cycleError,
          "Excluded the calendar to preserve cycle alignment" );
      return null;
    }

    for ( int slot = 0; slot < normalPosition; slot++ )
      calendar.getNormals().add( normals.get( slot ) );
    calendar.getExceptions().putAll( exceptions );
    if ( changedExceptions || normals.values().stream().anyMatch( m_changedDays::contains )
        || exceptions.values().stream().anyMatch( m_changedDays::contains ) )
      m_changedCalendars.add( calendar );
    return calendar;
  }

  /***************************************** selectDefault ****************************************/
  private boolean selectDefault( Plan plan, PlanLoadReport report, SavedAttribute savedDefault, boolean explicitlyUnset,
      HashMap<String, Calendar> byName, HashSet<String> ambiguousNames )
  {
    // recognise an explicit unset default while keeping the legacy fallback for empty or omitted names
    String name = savedDefault.value();
    boolean named = name != null && !name.isBlank();
    String lookup = calendarName( name );
    Calendar calendar = named && !ambiguousNames.contains( lookup ) ? byName.get( lookup ) : null;
    boolean lost = named && calendar == null;
    if ( !explicitlyUnset && calendar == null && !plan.getCalendars().isEmpty() )
      calendar = plan.getCalendar( 0 );
    plan.setDefaultCalendar( calendar );

    if ( lost )
      report.record( savedDefault, XmlLabels.XML_PLAN_DATA, null, XmlLabels.XML_CALENDAR,
          ambiguousNames.contains( lookup ) ? "The saved default calendar name is ambiguous"
              : "The saved default calendar was not found",
          calendar == null ? "Left the default calendar unset. Create a calendar before scheduling"
              : "Used '" + calendar.getName() + "' as the default calendar" );
    else if ( calendar == null )
    {
      boolean empty = plan.getCalendars().isEmpty();
      report.notice( savedDefault, XmlLabels.XML_PLAN_DATA, XmlLabels.XML_CALENDAR,
          empty ? "No usable calendars were loaded" : "The plan has no default calendar",
          empty ? "Left the default calendar unset. Create a calendar before scheduling"
              : "Choose a default calendar before scheduling" );
    }
    else if ( named && !name.equals( lookup ) )
      report.record( savedDefault, XmlLabels.XML_PLAN_DATA, null, XmlLabels.XML_CALENDAR,
          "The saved default calendar name required cleaning", "Used '" + calendar.getName() + "'" );
    return lost || calendar == null || changed( calendar );
  }

  /****************************************** resolveDay ******************************************/
  private DayType resolveDay( String text )
  {
    // resolve the saved position rather than indexing the compacted list of visible days
    int position = XmlTraversal.nonNegativeId( text, "Day reference" );
    DayType day = m_daysByPosition.get( position );
    if ( day == null )
      throw new IllegalArgumentException( "No usable day at saved position " + position );
    return day;
  }

  /******************************************* calendar *******************************************/
  Calendar calendar( int id )
  {
    // resolve a saved resource reference without using the compacted calendar list index
    return m_calendarsById.get( id );
  }

  /******************************************* changed ********************************************/
  boolean changed( Calendar calendar )
  {
    // indicate whether this effective calendar has repaired scheduling inputs
    return m_changedCalendars.contains( calendar );
  }

  /******************************************* dayName ********************************************/
  private static String dayName( String name )
  {
    // retain names accepted by the day model
    if ( name != null )
      try
      {
        return DayType.validatedName( name );
      }
      catch ( IllegalArgumentException ignored )
      {
        // an unusable name can be replaced without changing the definition
      }
    return null;
  }

  /**************************************** calendarName ******************************************/
  private static String calendarName( String name )
  {
    // retain names accepted by the calendar model
    try
    {
      return Calendar.validatedName( name );
    }
    catch ( IllegalArgumentException ignored )
    {
      return null;
    }
  }

  /******************************************* nextName *******************************************/
  private static String nextName( HashSet<String> reserved, String prefix, int index )
  {
    // avoid taking a valid supplied name that belongs to a later record
    String name = prefix + " " + index;
    while ( !reserved.add( name ) )
      name = prefix + " " + ++index;
    return name;
  }

  /************************************** reportExtraFields **************************************/
  private static void reportExtraFields( SavedRecord record, PlanLoadReport report, String section, String id,
      String... supported )
  {
    // retain diagnostics for fields this reader cannot round-trip
    var names = List.of( supported );
    for ( String field : record.fields().keySet() )
      if ( !names.contains( field ) )
        report.record( record.field( field ), section, id, field, "Unsupported attribute", "Skipped the attribute" );
  }
}
